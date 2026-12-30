/**
 * native-lib.cpp
 *
 * JNI Interface for PhotonCamera native functions.
 */
#include <algorithm>
#include <android/bitmap.h>
#include <GLES3/gl31.h>
#include <array>
#include <arm_neon.h>
#include <atomic>
#include <cctype>
#include <cerrno>
#include <cmath>
#include <chrono>
#include <cstring>
#include <exception>
#include <fstream>
#include <jni.h>
#include <limits>
#include <map>
#include <omp.h>
#include <string>
#include <thread>
#include <turbojpeg.h>
#include <unistd.h>
#include <vector>

#include "common.h"
#include "dng_bottlenecks.h"
#include "dng_lossless_jpeg.h"
#include "dng_memory.h"
#include "dng_memory_stream.h"
#include "dng_sdk_limits.h"
#include "dng_tag_codes.h"
#include "dng_tag_types.h"
#include "dng_tag_values.h"
#include "libraw/libraw.h"
#include "math_utils.h"
#include "fixed_raw_calibration.h"
#include "srgb_color_matrix_policy.h"
#include "dng_lens_shading.h"
#include "dng_warp_rectilinear.h"
#include "sony_lens_correction.h"

#ifndef LOG_TAG
#define LOG_TAG "native-lib"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, LOG_TAG, __VA_ARGS__)
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, LOG_TAG, __VA_ARGS__)
#endif

static jbyteArray encodeBitmapThumbnailToJpeg(JNIEnv *env,
                                              const libraw_processed_image_t *thumb,
                                              int quality = 90) {
  if (!thumb || !thumb->data || thumb->width <= 0 || thumb->height <= 0) {
    return nullptr;
  }

  if (thumb->colors != 1 && thumb->colors != 3) {
    LOGI("encodeBitmapThumbnailToJpeg: unsupported colors=%d", thumb->colors);
    return nullptr;
  }

  const int pixelFormat = thumb->colors == 3 ? TJPF_RGB : TJPF_GRAY;
  const int rowStride = thumb->width * thumb->colors;
  std::vector<unsigned char> converted;
  const unsigned char *src = thumb->data;

  if (thumb->bits == 16) {
    converted.resize(static_cast<size_t>(rowStride) * thumb->height);
    const auto *src16 = reinterpret_cast<const unsigned short *>(thumb->data);
    const size_t sampleCount =
        static_cast<size_t>(thumb->width) * thumb->height * thumb->colors;
    for (size_t i = 0; i < sampleCount; ++i) {
      converted[i] = static_cast<unsigned char>(src16[i] >> 8);
    }
    src = converted.data();
  } else if (thumb->bits != 8) {
    LOGI("encodeBitmapThumbnailToJpeg: unsupported bits=%d", thumb->bits);
    return nullptr;
  }

  tjhandle handle = tjInitCompress();
  if (!handle) {
    LOGE("encodeBitmapThumbnailToJpeg: tjInitCompress failed: %s",
         tjGetErrorStr());
    return nullptr;
  }

  unsigned char *jpegBuf = nullptr;
  unsigned long jpegSize = 0;
  const int ret =
      tjCompress2(handle, src, thumb->width, rowStride, thumb->height,
                  pixelFormat, &jpegBuf, &jpegSize, TJSAMP_420, quality,
                  TJFLAG_NOREALLOC | TJFLAG_FASTDCT);
  if (ret != 0 || !jpegBuf || jpegSize == 0) {
    LOGE("encodeBitmapThumbnailToJpeg: tjCompress2 failed: %s",
         tjGetErrorStr());
    if (jpegBuf) {
      tjFree(jpegBuf);
    }
    tjDestroy(handle);
    return nullptr;
  }

  jbyteArray result = env->NewByteArray(static_cast<jsize>(jpegSize));
  env->SetByteArrayRegion(result, 0, static_cast<jsize>(jpegSize),
                          reinterpret_cast<const jbyte *>(jpegBuf));
  tjFree(jpegBuf);
  tjDestroy(handle);
  return result;
}

static jobject createArgb8888Bitmap(JNIEnv *env, int width, int height) {
  jclass bitmapClass = env->FindClass("android/graphics/Bitmap");
  jclass configClass = env->FindClass("android/graphics/Bitmap$Config");
  jfieldID argb8888Field =
      env->GetStaticFieldID(configClass, "ARGB_8888",
                            "Landroid/graphics/Bitmap$Config;");
  jobject argb8888 = env->GetStaticObjectField(configClass, argb8888Field);
  jmethodID createBitmapMethod =
      env->GetStaticMethodID(bitmapClass, "createBitmap",
                             "(IILandroid/graphics/Bitmap$Config;)Landroid/graphics/Bitmap;");
  return env->CallStaticObjectMethod(bitmapClass, createBitmapMethod, width,
                                     height, argb8888);
}

static jobject createBitmapFromRgba(JNIEnv *env, int width, int height,
                                    const unsigned char *rgbaData,
                                    int strideBytes) {
  if (!rgbaData || width <= 0 || height <= 0) {
    return nullptr;
  }

  jobject bitmap = createArgb8888Bitmap(env, width, height);
  if (!bitmap) {
    LOGE("createBitmapFromRgba: failed to allocate Bitmap %dx%d", width,
         height);
    return nullptr;
  }

  void *pixels = nullptr;
  if (AndroidBitmap_lockPixels(env, bitmap, &pixels) != ANDROID_BITMAP_RESULT_SUCCESS ||
      !pixels) {
    LOGE("createBitmapFromRgba: failed to lock pixels");
    return nullptr;
  }

  AndroidBitmapInfo info;
  if (AndroidBitmap_getInfo(env, bitmap, &info) != ANDROID_BITMAP_RESULT_SUCCESS) {
    AndroidBitmap_unlockPixels(env, bitmap);
    LOGE("createBitmapFromRgba: failed to query bitmap info");
    return nullptr;
  }

  const auto *src = rgbaData;
  auto *dst = reinterpret_cast<unsigned char *>(pixels);
  for (int y = 0; y < height; ++y) {
    std::memcpy(dst + y * info.stride, src + y * strideBytes,
                static_cast<size_t>(width) * 4);
  }

  AndroidBitmap_unlockPixels(env, bitmap);
  return bitmap;
}

static jobject decodeJpegPreviewToBitmap(JNIEnv *env, const unsigned char *jpegData,
                                         unsigned long jpegSize) {
  if (!jpegData || jpegSize == 0) {
    return nullptr;
  }

  tjhandle handle = tjInitDecompress();
  if (!handle) {
    LOGE("decodeJpegPreviewToBitmap: tjInitDecompress failed: %s",
         tjGetErrorStr());
    return nullptr;
  }

  int width = 0;
  int height = 0;
  int subsamp = 0;
  auto *mutableJpegData = const_cast<unsigned char *>(jpegData);
  if (tjDecompressHeader2(handle, mutableJpegData, jpegSize, &width, &height,
                          &subsamp) != 0) {
    LOGE("decodeJpegPreviewToBitmap: header decode failed: %s",
         tjGetErrorStr());
    tjDestroy(handle);
    return nullptr;
  }

  constexpr int kPreviewMaxEdge = 512;
  int scaledWidth = width;
  int scaledHeight = height;
  const tjscalingfactor *scalingFactors = nullptr;
  int scalingFactorCount = 0;
  if (std::max(width, height) > kPreviewMaxEdge) {
    scalingFactors = tjGetScalingFactors(&scalingFactorCount);
    if (scalingFactors && scalingFactorCount > 0) {
      bool foundWithinLimit = false;
      for (int i = 0; i < scalingFactorCount; ++i) {
        const int candidateWidth = TJSCALED(width, scalingFactors[i]);
        const int candidateHeight = TJSCALED(height, scalingFactors[i]);
        const bool fitsLimit = std::max(candidateWidth, candidateHeight) <= kPreviewMaxEdge;
        if (fitsLimit && (!foundWithinLimit ||
            candidateWidth * candidateHeight > scaledWidth * scaledHeight)) {
          scaledWidth = candidateWidth;
          scaledHeight = candidateHeight;
          foundWithinLimit = true;
        } else if (!foundWithinLimit &&
                   candidateWidth * candidateHeight < scaledWidth * scaledHeight) {
          scaledWidth = candidateWidth;
          scaledHeight = candidateHeight;
        }
      }
    }
  }

  std::vector<unsigned char> rgba(static_cast<size_t>(scaledWidth) * scaledHeight * 4);
  if (tjDecompress2(handle, mutableJpegData, jpegSize, rgba.data(), scaledWidth,
                    scaledWidth * 4, scaledHeight, TJPF_RGBA,
                    TJFLAG_FASTUPSAMPLE | TJFLAG_FASTDCT) != 0) {
    LOGE("decodeJpegPreviewToBitmap: jpeg decode failed: %s", tjGetErrorStr());
    tjDestroy(handle);
    return nullptr;
  }

  tjDestroy(handle);
  return createBitmapFromRgba(env, scaledWidth, scaledHeight, rgba.data(), scaledWidth * 4);
}

static jobject convertBitmapThumbnailToBitmap(JNIEnv *env,
                                              const libraw_processed_image_t *thumb) {
  if (!thumb || !thumb->data || thumb->width <= 0 || thumb->height <= 0) {
    return nullptr;
  }

  if (thumb->colors != 1 && thumb->colors != 3) {
    LOGI("convertBitmapThumbnailToBitmap: unsupported colors=%d", thumb->colors);
    return nullptr;
  }

  const size_t pixelCount = static_cast<size_t>(thumb->width) * thumb->height;
  std::vector<unsigned char> rgba(pixelCount * 4);

  if (thumb->bits == 8) {
    for (size_t i = 0; i < pixelCount; ++i) {
      const size_t srcIndex = i * thumb->colors;
      const unsigned char r = thumb->colors == 3 ? thumb->data[srcIndex] : thumb->data[i];
      const unsigned char g = thumb->colors == 3 ? thumb->data[srcIndex + 1] : thumb->data[i];
      const unsigned char b = thumb->colors == 3 ? thumb->data[srcIndex + 2] : thumb->data[i];
      const size_t dstIndex = i * 4;
      rgba[dstIndex] = r;
      rgba[dstIndex + 1] = g;
      rgba[dstIndex + 2] = b;
      rgba[dstIndex + 3] = 255;
    }
  } else if (thumb->bits == 16) {
    const auto *src16 = reinterpret_cast<const unsigned short *>(thumb->data);
    for (size_t i = 0; i < pixelCount; ++i) {
      const size_t srcIndex = i * thumb->colors;
      const unsigned char r =
          static_cast<unsigned char>((thumb->colors == 3 ? src16[srcIndex] : src16[i]) >> 8);
      const unsigned char g = static_cast<unsigned char>(
          (thumb->colors == 3 ? src16[srcIndex + 1] : src16[i]) >> 8);
      const unsigned char b = static_cast<unsigned char>(
          (thumb->colors == 3 ? src16[srcIndex + 2] : src16[i]) >> 8);
      const size_t dstIndex = i * 4;
      rgba[dstIndex] = r;
      rgba[dstIndex + 1] = g;
      rgba[dstIndex + 2] = b;
      rgba[dstIndex + 3] = 255;
    }
  } else {
    LOGI("convertBitmapThumbnailToBitmap: unsupported bits=%d", thumb->bits);
    return nullptr;
  }

  return createBitmapFromRgba(env, thumb->width, thumb->height, rgba.data(),
                              thumb->width * 4);
}

struct Matrix3x3 {
  float m[9];

  Matrix3x3() {
    for (int i = 0; i < 9; i++)
      m[i] = 0;
  }

  static Matrix3x3 identity() {
    Matrix3x3 res;
    res.m[0] = res.m[4] = res.m[8] = 1.0f;
    return res;
  }

  Matrix3x3 multiply(const Matrix3x3 &other) const {
    Matrix3x3 res;
    for (int i = 0; i < 3; i++) {
      for (int j = 0; j < 3; j++) {
        res.m[i * 3 + j] = m[i * 3 + 0] * other.m[0 * 3 + j] +
                           m[i * 3 + 1] * other.m[1 * 3 + j] +
                           m[i * 3 + 2] * other.m[2 * 3 + j];
      }
    }
    return res;
  }

  Matrix3x3 invert() const {
    float det = m[0] * (m[4] * m[8] - m[5] * m[7]) -
                m[1] * (m[3] * m[8] - m[5] * m[6]) +
                m[2] * (m[3] * m[7] - m[4] * m[6]);

    if (std::abs(det) < 1e-12f)
      return identity();

    float invDet = 1.0f / det;
    Matrix3x3 res;
    res.m[0] = (m[4] * m[8] - m[5] * m[7]) * invDet;
    res.m[1] = (m[2] * m[7] - m[1] * m[8]) * invDet;
    res.m[2] = (m[1] * m[5] - m[2] * m[4]) * invDet;
    res.m[3] = (m[5] * m[6] - m[3] * m[8]) * invDet;
    res.m[4] = (m[0] * m[8] - m[2] * m[6]) * invDet;
    res.m[5] = (m[2] * m[3] - m[0] * m[5]) * invDet;
    res.m[6] = (m[3] * m[7] - m[4] * m[6]) * invDet;
    res.m[7] = (m[1] * m[6] - m[0] * m[7]) * invDet;
    res.m[8] = (m[0] * m[4] - m[1] * m[3]) * invDet;
    return res;
  }
};


static float illuminantToTemp(int illuminant);

static int quadChannelIndexForPattern(int cfaPattern, int col, int row) {
  const int pattern = cfaPattern >= 8 ? cfaPattern - 8
                                      : (cfaPattern >= 4 ? cfaPattern - 4 : cfaPattern);
  const int blockSize = cfaPattern >= 8 ? 4 : 2;
  const int blockCol = (col / blockSize) & 1;
  const int blockRow = (row / blockSize) & 1;
  if (pattern == 0) { // Quad RGGB
    return blockRow == 0 ? (blockCol == 0 ? 0 : 1) : (blockCol == 0 ? 2 : 3);
  }
  if (pattern == 1) { // Quad GRBG
    return blockRow == 0 ? (blockCol == 0 ? 1 : 0) : (blockCol == 0 ? 3 : 2);
  }
  if (pattern == 2) { // Quad GBRG
    return blockRow == 0 ? (blockCol == 0 ? 2 : 3) : (blockCol == 0 ? 0 : 1);
  }
  return blockRow == 0 ? (blockCol == 0 ? 3 : 2) : (blockCol == 0 ? 1 : 0);
}

static int gcdInt(int a, int b) {
  a = std::abs(a);
  b = std::abs(b);
  while (b != 0) {
    const int t = a % b;
    a = b;
    b = t;
  }
  return a == 0 ? 1 : a;
}

static bool computeQuadDngBlackLevels(LibRaw &rawProcessor, int cfaPattern,
                                      int left, int top, float out[4]) {
  if (cfaPattern < 4 || cfaPattern > 11)
    return false;

  const auto &levels = rawProcessor.imgdata.color.dng_levels;
  const int cols = static_cast<int>(levels.dng_cblack[4]);
  const int rows = static_cast<int>(levels.dng_cblack[5]);
  const int repeatCount = cols * rows;
  if (cols <= 0 || rows <= 0 || repeatCount > LIBRAW_CBLACK_SIZE - 7) {
    const float scalarBlack =
        levels.dng_fblack > 0.0f ? levels.dng_fblack : static_cast<float>(levels.dng_black);
    if (scalarBlack <= 0.0f)
      return false;
    for (int i = 0; i < 4; ++i)
      out[i] = scalarBlack;
    return true;
  }

  const int cfaPeriod = cfaPattern >= 8 ? 8 : 4;
  const int periodX = (cfaPeriod / gcdInt(cfaPeriod, cols)) * cols;
  const int periodY = (cfaPeriod / gcdInt(cfaPeriod, rows)) * rows;
  double sums[4] = {0.0, 0.0, 0.0, 0.0};
  int counts[4] = {0, 0, 0, 0};
  bool hasRepeatValue = false;

  for (int y = 0; y < periodY; ++y) {
    for (int x = 0; x < periodX; ++x) {
      const int channel = quadChannelIndexForPattern(cfaPattern, x, y);
      const int blackRow = ((top + y) % rows + rows) % rows;
      const int blackCol = ((left + x) % cols + cols) % cols;
      const float repeatBlack = levels.dng_fcblack[6 + blackRow * cols + blackCol];
      hasRepeatValue = hasRepeatValue || std::abs(repeatBlack) > 1e-6f;
      sums[channel] += static_cast<double>(levels.dng_fblack + repeatBlack);
      counts[channel] += 1;
    }
  }

  if (!hasRepeatValue && std::abs(levels.dng_fblack) <= 1e-6f)
    return false;

  for (int i = 0; i < 4; ++i) {
    if (counts[i] <= 0)
      return false;
    out[i] = static_cast<float>(sums[i] / static_cast<double>(counts[i]));
  }
  return true;
}

static void computeEffectiveBlackLevels(LibRaw &rawProcessor, int cfaPattern,
                                        int left, int top, float out[4]) {
  if (computeQuadDngBlackLevels(rawProcessor, cfaPattern, left, top, out))
    return;

  const float base = static_cast<float>(rawProcessor.imgdata.color.black);
  const unsigned cols = rawProcessor.imgdata.color.cblack[4];
  const unsigned rows = rawProcessor.imgdata.color.cblack[5];
  for (int ch = 0; ch < 4; ++ch) {
    float total = base + static_cast<float>(rawProcessor.imgdata.color.cblack[ch]);
    // Add the repeat pattern contribution for this CFA channel.
    if (cols > 0 && rows > 0) {
      float sum = 0.0f;
      int count = 0;
      for (unsigned r = 0; r < rows; ++r) {
        for (unsigned c = 0; c < cols; ++c) {
          if (rawProcessor.FC(r, c) == ch) {
            sum += static_cast<float>(
                rawProcessor.imgdata.color.cblack[6 + r * cols + c]);
            ++count;
          }
        }
      }
      if (count > 0) {
        total += sum / static_cast<float>(count);
      }
    }
    out[ch] = total;
  }
}

struct DngBlackLevelTags {
  int blackRepeatRows = 0;
  int blackRepeatCols = 0;
  std::vector<double> blackLevel;
  std::vector<double> blackDeltaH;
  std::vector<double> blackDeltaV;
  std::array<double, 3> whiteLevel = {};
};

struct DngRawTagInfo : DngBlackLevelTags {
  bool hasActiveArea = false;
  int activeArea[4] = {0, 0, 0, 0}; // top, left, bottom, right
  bool hasDefaultCropOrigin = false;
  double defaultCropOrigin[2] = {0.0, 0.0}; // horizontal, vertical; relative to ActiveArea
  bool hasDefaultCropSize = false;
  double defaultCropSize[2] = {0.0, 0.0}; // horizontal, vertical
  bool hasAsShotWhiteXY = false;
  float asShotWhiteXY[2] = {0.0f, 0.0f};
  bool hasShadowScale = false;
  float shadowScale = 1.0f;
  bool dngOutputReferred = false;
  int maskedAreaCount = 0;
  bool hasLinearRawLevels = false;
  bool hasFixBadPixelsList = false;
  std::vector<float> warpRectilinear;
  std::vector<int> warpRectilinearFlags;
};

static std::vector<double> maxDngBlackDeltaByPhase(
    const std::vector<double> &deltas, int period) {
  std::vector<double> maxima(period, 0.0);
  for (size_t i = 0; i < deltas.size(); ++i) {
    const size_t phase = i % period;
    maxima[phase] = i < static_cast<size_t>(period)
                        ? deltas[i]
                        : std::max(maxima[phase], deltas[i]);
  }
  return maxima;
}

// LibRaw has already applied LinearizationTable. Finish mapping the decoded camera
// samples to the normalized uint16 range expected by all LinearRaw render paths.
static bool normalizeDngLinearRgb(ushort *pixels, int width, int height,
                                  const DngRawTagInfo &tags,
                                  int sourceChannels, double sampleScale,
                                  double defaultWhite) {
  constexpr size_t channels = 3;
  const int rows = tags.blackRepeatRows > 0 ? tags.blackRepeatRows : 1;
  const int cols = tags.blackRepeatCols > 0 ? tags.blackRepeatCols : 1;
  const size_t patternSize = static_cast<size_t>(rows) * cols * sourceChannels;
  if (!tags.hasLinearRawLevels || sourceChannels < 3 || sourceChannels > 4 ||
      rows > kMaxBlackPattern || cols > kMaxBlackPattern ||
      (!tags.blackLevel.empty() && tags.blackLevel.size() != 1 &&
       tags.blackLevel.size() != patternSize) ||
      (!tags.blackDeltaH.empty() && tags.blackDeltaH.size() != static_cast<size_t>(width)) ||
      (!tags.blackDeltaV.empty() && tags.blackDeltaV.size() != static_cast<size_t>(height))) {
    return false;
  }

  std::vector<double> black(patternSize, 0.0);
  if (tags.blackLevel.size() == 1) {
    std::fill(black.begin(), black.end(), tags.blackLevel.front());
  } else if (!tags.blackLevel.empty()) {
    black = tags.blackLevel;
  }
  const auto maxH = maxDngBlackDeltaByPhase(tags.blackDeltaH, cols);
  const auto maxV = maxDngBlackDeltaByPhase(tags.blackDeltaV, rows);
  // DNG's rescaling denominator uses the maximum black level of each sample
  // plane. Only the subtraction varies with the pixel position.
  std::array<double, channels> maxBlack;
  maxBlack.fill(std::numeric_limits<double>::lowest());
  for (int row = 0; row < rows; ++row) {
    for (int col = 0; col < cols; ++col) {
      for (size_t ch = 0; ch < channels; ++ch) {
        const size_t index = (row * cols + col) * sourceChannels + ch;
        maxBlack[ch] = std::max(maxBlack[ch], black[index] + maxH[col] + maxV[row]);
      }
    }
  }

  const auto &white = tags.whiteLevel;
  std::array<double, channels> scale;
  for (size_t ch = 0; ch < channels; ++ch) {
    const double whiteLevel = white[ch] > 0 ? white[ch] : (white[0] > 0 ? white[0] : defaultWhite);
    const double range = whiteLevel - maxBlack[ch];
    if (range <= 0.0)
      return false;
    scale[ch] = 65535.0 / (range * sampleScale);
  }
  LOGI("LinearRaw levels: maxBlack=%f,%f,%f scale=%f,%f,%f",
       maxBlack[0], maxBlack[1], maxBlack[2], scale[0], scale[1], scale[2]);
  if (std::all_of(black.begin(), black.end(), [](double value) { return value == 0.0; }) &&
      tags.blackDeltaH.empty() && tags.blackDeltaV.empty() &&
      scale[0] == 1.0 && scale[1] == 1.0 && scale[2] == 1.0) {
    return true;
  }

  // Precompute the column component of black subtraction for each row phase.
  const size_t rowSamples = static_cast<size_t>(width) * channels;
  std::vector<double> columnBlack(static_cast<size_t>(rows) * rowSamples);
  for (int row = 0; row < rows; ++row) {
    for (int col = 0; col < width; ++col) {
      const double deltaH = tags.blackDeltaH.empty() ? 0.0 : tags.blackDeltaH[col];
      for (size_t ch = 0; ch < channels; ++ch) {
        const size_t index = (row * cols + col % cols) * sourceChannels + ch;
        columnBlack[row * rowSamples + col * channels + ch] = (black[index] + deltaH) * sampleScale;
      }
    }
  }
  for (int y = 0; y < height; ++y) {
    const double deltaV = tags.blackDeltaV.empty() ? 0.0 : tags.blackDeltaV[y] * sampleScale;
    const double *blackRow = columnBlack.data() + (y % rows) * rowSamples;
    ushort *pixelRow = pixels + y * rowSamples;
    for (size_t i = 0; i < rowSamples; i += channels) {
      for (size_t ch = 0; ch < channels; ++ch) {
        const double value = (pixelRow[i + ch] - blackRow[i + ch] - deltaV) * scale[ch];
        pixelRow[i + ch] = static_cast<ushort>(std::clamp(value, 0.0, 65535.0) + 0.5);
      }
    }
  }
  return true;
}

static int bayerBlackLevelIndexForPattern(int cfaPattern, int col, int row) {
  const int r = row & 1;
  const int c = col & 1;
  if (cfaPattern == 0) { // RGGB
    return r == 0 ? (c == 0 ? 0 : 1) : (c == 0 ? 2 : 3);
  }
  if (cfaPattern == 1) { // GRBG
    return r == 0 ? (c == 0 ? 1 : 0) : (c == 0 ? 3 : 2);
  }
  if (cfaPattern == 2) { // GBRG
    return r == 0 ? (c == 0 ? 2 : 3) : (c == 0 ? 0 : 1);
  }
  return r == 0 ? (c == 0 ? 3 : 2) : (c == 0 ? 1 : 0);
}

static void mapLibRawBlackLevelsForGpu(LibRaw &rawProcessor, int cfaPattern,
                                       int left, int top,
                                       const float librawBlackLevels[4],
                                       float active2x2[4],
                                       float exportedRggb[4]) {
  for (int i = 0; i < 4; ++i) {
    active2x2[i] = 0.0f;
    exportedRggb[i] = librawBlackLevels[i];
  }

  active2x2[0] = librawBlackLevels[rawProcessor.FC(top, left)];
  active2x2[1] = librawBlackLevels[rawProcessor.FC(top, left + 1)];
  active2x2[2] = librawBlackLevels[rawProcessor.FC(top + 1, left)];
  active2x2[3] = librawBlackLevels[rawProcessor.FC(top + 1, left + 1)];

  bool filled[4] = {false, false, false, false};
  const int period = cfaPattern >= 4 ? (cfaPattern >= 8 ? 8 : 4) : 2;
  for (int row = 0; row < period; ++row) {
    for (int col = 0; col < period; ++col) {
      const int srcChannel = rawProcessor.FC(top + row, left + col);
      if (srcChannel < 0 || srcChannel > 3)
        continue;
      const int dstChannel = cfaPattern >= 4
                                 ? quadChannelIndexForPattern(cfaPattern, col, row)
                                 : bayerBlackLevelIndexForPattern(cfaPattern, col, row);
      if (dstChannel >= 0 && dstChannel < 4) {
        exportedRggb[dstChannel] = librawBlackLevels[srcChannel];
        filled[dstChannel] = true;
      }
    }
  }

  for (int i = 0; i < 4; ++i) {
    if (!filled[i]) {
      exportedRggb[i] = active2x2[std::min(i, 3)];
    }
  }
}

static bool mapDngTagBlackLevelsForGpu(const DngRawTagInfo &rawTags,
                                       int cfaPattern,
                                       float exportedRggb[4]) {
  if (rawTags.blackLevel.empty())
    return false;

  const bool hasRepeatDimensions =
      rawTags.blackRepeatRows > 0 && rawTags.blackRepeatCols > 0;
  const int inferredSide = rawTags.blackLevel.size() >= 4 ? 2 : 1;
  const int rows = hasRepeatDimensions ? rawTags.blackRepeatRows : inferredSide;
  const int cols = hasRepeatDimensions ? rawTags.blackRepeatCols : inferredSide;
  const size_t patternCount = static_cast<size_t>(rows) * cols;
  if (rawTags.blackLevel.size() < patternCount)
    return false;

  double sums[4] = {};
  int counts[4] = {};
  for (int row = 0; row < rows; ++row) {
    for (int col = 0; col < cols; ++col) {
      const double value = rawTags.blackLevel[static_cast<size_t>(row) * cols + col];
      if (!std::isfinite(value))
        return false;
      const int channel = cfaPattern >= 4
                              ? quadChannelIndexForPattern(cfaPattern, col, row)
                              : bayerBlackLevelIndexForPattern(cfaPattern, col, row);
      if (channel < 0 || channel >= 4)
        return false;
      sums[channel] += value;
      counts[channel]++;
    }
  }

  if (patternCount == 1) {
    for (int channel = 0; channel < 4; ++channel)
      exportedRggb[channel] = static_cast<float>(sums[0]);
    return true;
  }
  for (int channel = 0; channel < 4; ++channel) {
    if (counts[channel] <= 0)
      return false;
    exportedRggb[channel] = static_cast<float>(sums[channel] / counts[channel]);
  }
  return true;
}

static bool applyDngBlackLevelDeltas(LibRaw &rawProcessor,
                                     const DngRawTagInfo &rawTags) {
  if (rawTags.blackDeltaH.empty() && rawTags.blackDeltaV.empty()) {
    return false;
  }
  if (!rawProcessor.imgdata.rawdata.raw_image) {
    return false;
  }

  const int rawWidth = rawProcessor.imgdata.sizes.raw_width;
  const int rawHeight = rawProcessor.imgdata.sizes.raw_height;
  const int rawPitch = rawProcessor.imgdata.sizes.raw_pitch > 0
                           ? rawProcessor.imgdata.sizes.raw_pitch / static_cast<int>(sizeof(ushort))
                           : rawWidth;
  int activeTop = rawTags.hasActiveArea ? rawTags.activeArea[0]
                                        : static_cast<int>(rawProcessor.imgdata.sizes.top_margin);
  int activeLeft = rawTags.hasActiveArea ? rawTags.activeArea[1]
                                         : static_cast<int>(rawProcessor.imgdata.sizes.left_margin);
  int activeBottom = rawTags.hasActiveArea
                         ? rawTags.activeArea[2]
                         : activeTop + static_cast<int>(rawProcessor.imgdata.sizes.height);
  int activeRight = rawTags.hasActiveArea
                        ? rawTags.activeArea[3]
                        : activeLeft + static_cast<int>(rawProcessor.imgdata.sizes.width);
  activeTop = std::clamp(activeTop, 0, rawHeight);
  activeBottom = std::clamp(activeBottom, activeTop, rawHeight);
  activeLeft = std::clamp(activeLeft, 0, rawWidth);
  activeRight = std::clamp(activeRight, activeLeft, rawWidth);

  const int activeWidth = activeRight - activeLeft;
  const int activeHeight = activeBottom - activeTop;
  if (activeWidth <= 0 || activeHeight <= 0) {
    return false;
  }
  if (!rawTags.blackDeltaH.empty() &&
      rawTags.blackDeltaH.size() != static_cast<size_t>(activeWidth)) {
    LOGI("dng black delta: skip H count=%zu activeWidth=%d",
         rawTags.blackDeltaH.size(), activeWidth);
    return false;
  }
  if (!rawTags.blackDeltaV.empty() &&
      rawTags.blackDeltaV.size() != static_cast<size_t>(activeHeight)) {
    LOGI("dng black delta: skip V count=%zu activeHeight=%d",
         rawTags.blackDeltaV.size(), activeHeight);
    return false;
  }

  bool hasNonZeroDelta = false;
  for (double value : rawTags.blackDeltaH) {
    if (std::abs(value) > 1e-9) {
      hasNonZeroDelta = true;
      break;
    }
  }
  for (double value : rawTags.blackDeltaV) {
    if (std::abs(value) > 1e-9) {
      hasNonZeroDelta = true;
      break;
    }
  }
  if (!hasNonZeroDelta) {
    return false;
  }

  auto *rawImage = rawProcessor.imgdata.rawdata.raw_image;
  for (int y = activeTop; y < activeBottom; ++y) {
    const double rowDelta = rawTags.blackDeltaV.empty()
                                ? 0.0
                                : rawTags.blackDeltaV[static_cast<size_t>(y - activeTop)];
    for (int x = activeLeft; x < activeRight; ++x) {
      const double colDelta = rawTags.blackDeltaH.empty()
                                  ? 0.0
                                  : rawTags.blackDeltaH[static_cast<size_t>(x - activeLeft)];
      const double delta = rowDelta + colDelta;
      if (std::abs(delta) <= 1e-9) {
        continue;
      }
      const int index = y * rawPitch + x;
      const double corrected = static_cast<double>(rawImage[index]) - delta;
      rawImage[index] = static_cast<ushort>(
          std::clamp(static_cast<int>(std::lround(corrected)), 0, 65535));
    }
  }
  return true;
}


// Metadata-based black level calculation is now handled by computeEffectiveBlackLevels.


static jfloatArray buildDngLensShadingArray(JNIEnv *env, LibRaw &rawProcessor,
                                            int cfaPattern, int activeLeft, int activeTop,
                                            bool includeStage2,
                                            int &outWidth, int &outHeight,
                                            float outGrid[8]) {
  outWidth = 0;
  outHeight = 0;
  const int activeWidth = std::max(1, static_cast<int>(rawProcessor.imgdata.sizes.width));
  const int activeHeight = std::max(1, static_cast<int>(rawProcessor.imgdata.sizes.height));
  outGrid[0] = 0.0f;
  outGrid[1] = 0.0f;
  outGrid[2] = 1.0f;
  outGrid[3] = 1.0f;
  outGrid[4] = 0.0f;
  outGrid[5] = 0.0f;
  outGrid[6] = static_cast<float>(activeWidth);
  outGrid[7] = static_cast<float>(activeHeight);

  const auto &opcode2 = rawProcessor.imgdata.color.dng_levels.rawopcodes[1];
  const auto &opcode3 = rawProcessor.imgdata.color.dng_levels.rawopcodes[2];
  const uint8_t *opcode2Data =
      includeStage2 ? static_cast<const uint8_t *>(opcode2.data) : nullptr;
  const size_t opcode2Len = includeStage2 ? static_cast<size_t>(opcode2.len) : 0u;
  const uint8_t *opcode3Data = static_cast<const uint8_t *>(opcode3.data);
  const size_t opcode3Len = static_cast<size_t>(opcode3.len);

  const bool isQuadBayer = cfaPattern >= 4 && cfaPattern <= 11;
  auto resolveCfaChannel = [&](uint32_t row, uint32_t col) -> int {
    if (isQuadBayer) {
      const int relX = static_cast<int>(col) - activeLeft;
      const int relY = static_cast<int>(row) - activeTop;
      return quadChannelIndexForPattern(cfaPattern, relX, relY);
    }
    const int cfa = rawProcessor.FC(static_cast<int>(row), static_cast<int>(col));
    if (cfa == 0) {
      return 0; // R
    }
    if (cfa == 1) {
      return 1; // Gr
    }
    if (cfa == 2) {
      return 3; // B in LibRaw CFA order, packed as A
    }
    return 2; // Gb
  };

  photon::DngLensShadingResult lsc;
  if (!photon::buildDngLensShadingMap(opcode2Data, opcode2Len, opcode3Data, opcode3Len,
                                      activeWidth, activeHeight, resolveCfaChannel, lsc)) {
    return nullptr;
  }

  outWidth = lsc.width;
  outHeight = lsc.height;
  for (int i = 0; i < 8; ++i) {
    outGrid[i] = lsc.grid[i];
  }
  jfloatArray result = env->NewFloatArray(static_cast<jsize>(lsc.packed.size()));
  if (!result) {
    return nullptr;
  }
  env->SetFloatArrayRegion(result, 0, static_cast<jsize>(lsc.packed.size()), lsc.packed.data());
  LOGI("dng gain map export: %dx%d origin=(%f,%f) spacing=(%f,%f) bounds=(%f,%f,%f,%f) "
       "exact=%d stage2Maps=%d stage3Maps=%d stage3Vignettes=%d mode=%s",
       outWidth, outHeight, outGrid[0], outGrid[1], outGrid[2], outGrid[3],
       outGrid[4], outGrid[5], outGrid[6], outGrid[7],
       lsc.usedExactGrid ? 1 : 0, lsc.stage2GainMapCount, lsc.stage3GainMapCount,
       lsc.stage3VignetteCount, isQuadBayer ? "quad-parity" : "dng-parity");
  return result;
}

static float illuminantToTemp(int illuminant) {
  switch (illuminant) {
  case 1:
    return 5500.0f;
  case 2:
    return 4150.0f;
  case 3:
    return 2850.0f;
  case 4:
    return 5500.0f;
  case 9:
    return 5500.0f;
  case 10:
    return 6500.0f;
  case 11:
    return 7500.0f;
  case 12:
    return 6400.0f;
  case 13:
    return 5050.0f;
  case 14:
    return 4150.0f;
  case 15:
    return 3525.0f;
  case 16:
    return 2925.0f;
  case 17:
    return 2850.0f;
  case 18:
    return 5500.0f;
  case 19:
    return 6500.0f;
  case 20:
    return 5500.0f;
  case 21:
    return 6500.0f;
  case 22:
    return 7500.0f;
  case 23:
    return 5000.0f;
  case 24:
    return 3200.0f;
  default:
    return 0.0f;
  }
}

static bool hasMatrixSignal(const Matrix3x3 &matrix) {
  float sum = 0.0f;
  for (float value : matrix.m) {
    if (!std::isfinite(value)) {
      return false;
    }
    sum += std::abs(value);
  }
  return sum > 0.01f;
}

// Mirrors RawColorCalibrationPolicy. Check IEEE bits because this target uses
// -ffast-math, under which std::isfinite alone is not a reliable input validator.
static bool isUsableSourceMatrix(const Matrix3x3 &matrix, bool forward = false) {
  double scale = 0.0, signal = 0.0;
  for (float value : matrix.m) {
    uint32_t bits;
    memcpy(&bits, &value, sizeof(bits));
    if ((bits & 0x7f800000u) == 0x7f800000u) return false;
    const double magnitude = std::abs(static_cast<double>(value));
    scale = std::max(scale, magnitude);
    signal += magnitude;
  }
  if (signal <= 0.01) return false;
  double m[9];
  for (int i = 0; i < 9; ++i) m[i] = matrix.m[i] / scale;
  const double det = m[0] * (m[4] * m[8] - m[5] * m[7]) -
      m[1] * (m[3] * m[8] - m[5] * m[6]) + m[2] * (m[3] * m[7] - m[4] * m[6]);
  if (std::abs(det) <= 1e-6) return false;
  if (forward) {
    for (int row = 0; row < 3; ++row)
      if (m[row * 3] + m[row * 3 + 1] + m[row * 3 + 2] <= 1e-6) return false;
  }
  return true;
}

static jfloatArray matrixToJava(JNIEnv *env, const Matrix3x3 &matrix) {
  jfloatArray result = env->NewFloatArray(9);
  if (result) {
    env->SetFloatArrayRegion(result, 0, 9, matrix.m);
  }
  return result;
}

static jobject createRawCameraCalibration(
    JNIEnv *env, bool hasColor1, const Matrix3x3 &colorMatrix1,
    bool hasColor2, const Matrix3x3 &colorMatrix2, int illuminant1,
    int illuminant2, bool hasAnalogBalance,
    const std::array<float, 3> &analogBalance, bool hasCalibration1,
    const Matrix3x3 &cameraCalibration1, bool hasCalibration2,
    const Matrix3x3 &cameraCalibration2, bool hasForward1,
    const Matrix3x3 &forwardMatrix1, bool hasForward2,
    const Matrix3x3 &forwardMatrix2) {
  if (!hasColor1 && !hasColor2 && !hasForward1 && !hasForward2) {
    return nullptr;
  }

  jclass calibrationClass =
      env->FindClass("com/hinnka/mycamera/raw/RawCameraCalibration");
  if (!calibrationClass) {
    return nullptr;
  }
  jmethodID constructor = env->GetMethodID(
      calibrationClass, "<init>", "([F[FII[F[F[F[F[F)V");
  if (!constructor) {
    env->DeleteLocalRef(calibrationClass);
    return nullptr;
  }

  jfloatArray color1 = hasColor1 ? matrixToJava(env, colorMatrix1) : nullptr;
  jfloatArray color2 = hasColor2 ? matrixToJava(env, colorMatrix2) : nullptr;
  jfloatArray forward1 = hasForward1 ? matrixToJava(env, forwardMatrix1) : nullptr;
  jfloatArray forward2 = hasForward2 ? matrixToJava(env, forwardMatrix2) : nullptr;
  jfloatArray analog = nullptr;
  if (hasAnalogBalance) {
    analog = env->NewFloatArray(3);
    if (analog) {
      env->SetFloatArrayRegion(analog, 0, 3, analogBalance.data());
    }
  }
  jfloatArray calibration1 =
      hasCalibration1 ? matrixToJava(env, cameraCalibration1) : nullptr;
  jfloatArray calibration2 =
      hasCalibration2 ? matrixToJava(env, cameraCalibration2) : nullptr;
  jobject result = env->NewObject(calibrationClass, constructor, color1, color2,
                                  illuminant1, illuminant2, analog,
                                  calibration1, calibration2, forward1, forward2);
  if (color1) env->DeleteLocalRef(color1);
  if (color2) env->DeleteLocalRef(color2);
  if (forward1) env->DeleteLocalRef(forward1);
  if (forward2) env->DeleteLocalRef(forward2);
  if (analog) env->DeleteLocalRef(analog);
  if (calibration1) env->DeleteLocalRef(calibration1);
  if (calibration2) env->DeleteLocalRef(calibration2);
  env->DeleteLocalRef(calibrationClass);
  return result;
}

static bool isSrgbPlaceholderForwardMatrixPair(const libraw_dng_color_t &first,
                                              const libraw_dng_color_t &second) {
  const unsigned type = first.forwardmatrix_original_type;
  if ((type != LIBRAW_EXIFTAG_TYPE_SRATIONAL &&
       type != LIBRAW_EXIFTAG_TYPE_RATIONAL) ||
      type != second.forwardmatrix_original_type ||
      memcmp(first.forwardmatrix_original, second.forwardmatrix_original,
             sizeof(first.forwardmatrix_original)) != 0) {
    return false;
  }
  // Bradford-adapted sRGB -> XYZ(D50), quantized to 1/128. Same signature
  // as ForwardMatrixPolicy.kt; compare before normalization or interpolation.
  static constexpr int numerators[9] = {56, 49, 18, 28, 92, 8, 2, 12, 91};
  for (int i = 0; i < 9; ++i) {
    const int64_t numerator = type == LIBRAW_EXIFTAG_TYPE_SRATIONAL
        ? static_cast<int32_t>(first.forwardmatrix_original[i * 2])
        : static_cast<int64_t>(first.forwardmatrix_original[i * 2]);
    const int64_t denominator = type == LIBRAW_EXIFTAG_TYPE_SRATIONAL
        ? static_cast<int32_t>(first.forwardmatrix_original[i * 2 + 1])
        : static_cast<int64_t>(first.forwardmatrix_original[i * 2 + 1]);
    if (denominator == 0 || numerator * 128 != numerators[i] * denominator)
      return false;
  }
  return true;
}

// RawColorCalibrationMode.nativeCode.
enum ColorCalibrationMode : int {
  kColorCalibrationAuto = 0,
  kColorCalibrationDngDefault = 1,
  kColorCalibrationBuiltIn = 2,
};

struct SourceCalibrationSelection {
  bool useSource = false;  // false: no usable ColorMatrix1, use the legacy chain
  bool useForward = false;
  bool keepSlot2 = false;
  bool useFixed = false;  // BUILT_IN: fixed_raw_calibration replaces the source
};

// Same order as RawColorCalibrationPolicy.kt. Auto: a usable ForwardMatrix set keeps
// the source calibration as is: ColorMatrix then only locates the scene white, so an
// sRGB placeholder ColorMatrix is kept. Otherwise ForwardMatrix is dropped and the
// ColorMatrix is used alone, sRGB placeholder included; a placeholder second slot
// is dropped only next to a real first slot. DngDefault keeps that order with
// structural checks only. BuiltIn replaces any DNG calibration with the fixed one.
// Without a structurally usable ColorMatrix1 (including non-DNG RAW) the LibRaw
// fallback chain applies.
static SourceCalibrationSelection selectSourceCalibration(
    const libraw_dng_color_t *dngColor, const Matrix3x3 &colorMatrix1,
    const Matrix3x3 &colorMatrix2, int illuminant1, int illuminant2,
    const Matrix3x3 &forwardMatrix1, const Matrix3x3 &forwardMatrix2,
    int mode, bool isDngInput) {
  if (mode == kColorCalibrationBuiltIn) {
    if (!isDngInput) return {};
    LOGI("Using built-in fixed DNG calibration (ColorMatrix only)");
    SourceCalibrationSelection fixed;
    fixed.useFixed = true;
    return fixed;
  }
  const bool detect = mode != kColorCalibrationDngDefault;
  const bool rejectForward =
      detect && isSrgbPlaceholderForwardMatrixPair(dngColor[0], dngColor[1]);
  if (rejectForward) {
    LOGI("Ignoring identical 1/128-quantized sRGB-to-XYZ(D50) ForwardMatrix pair");
  }
  const bool hasForward1 = !rejectForward && dngColor[0].forwardmatrix_original_type != 0;
  const bool hasForward2 = !rejectForward && dngColor[1].forwardmatrix_original_type != 0;
  const bool forwardUsable = hasForward1 && isUsableSourceMatrix(forwardMatrix1, detect) &&
      (!hasForward2 || isUsableSourceMatrix(forwardMatrix2, detect));
  if (forwardUsable && isUsableSourceMatrix(colorMatrix1)) {
    return {true, true, isUsableSourceMatrix(colorMatrix2)};
  }
  if (hasForward1 || hasForward2) {
    LOGI("Ignoring unusable ForwardMatrix set; using ColorMatrix only");
  }
  if (!isUsableSourceMatrix(colorMatrix1)) return {};
  if (!detect) return {true, false, isUsableSourceMatrix(colorMatrix2)};
  const bool placeholder1 = srgb_color_matrix_policy::isPlaceholder(colorMatrix1.m, illuminant1);
  if (placeholder1) {
    LOGI("Keeping sRGB placeholder ColorMatrix, illuminant=%d", illuminant1);
  }
  const bool keepSlot2 = isUsableSourceMatrix(colorMatrix2) &&
      (placeholder1 || !srgb_color_matrix_policy::isPlaceholder(colorMatrix2.m, illuminant2));
  return {true, false, keepSlot2};
}

static std::array<float, 3> multiplyMatrixVector(const Matrix3x3 &matrix,
                                                 const std::array<float, 3> &v) {
  return {matrix.m[0] * v[0] + matrix.m[1] * v[1] + matrix.m[2] * v[2],
          matrix.m[3] * v[0] + matrix.m[4] * v[1] + matrix.m[5] * v[2],
          matrix.m[6] * v[0] + matrix.m[7] * v[1] + matrix.m[8] * v[2]};
}

static bool xyzToXy(const std::array<float, 3> &xyz,
                    std::array<float, 2> &xy) {
  const float sum = xyz[0] + xyz[1] + xyz[2];
  if (sum <= 1e-6f || !std::isfinite(sum)) {
    return false;
  }
  xy = {xyz[0] / sum, xyz[1] / sum};
  return std::isfinite(xy[0]) && std::isfinite(xy[1]);
}

static bool xyToXyz(const std::array<float, 2> &xy,
                    std::array<float, 3> &xyz) {
  if (!std::isfinite(xy[0]) || !std::isfinite(xy[1]) || xy[0] <= 0.0f ||
      xy[1] <= 0.0f || xy[0] + xy[1] >= 1.0f) {
    return false;
  }
  xyz = {xy[0] / xy[1], 1.0f, (1.0f - xy[0] - xy[1]) / xy[1]};
  return std::isfinite(xyz[0]) && std::isfinite(xyz[1]) &&
         std::isfinite(xyz[2]);
}

static float xyCoordToTemperature(const std::array<float, 2> &xy) {
  struct TempEntry {
    double reciprocal;
    double u;
    double v;
    double slope;
  };
  static constexpr TempEntry table[] = {
      {0.0, 0.18006, 0.26352, -0.24341},
      {10.0, 0.18066, 0.26589, -0.25479},
      {20.0, 0.18133, 0.26846, -0.26876},
      {30.0, 0.18208, 0.27119, -0.28539},
      {40.0, 0.18293, 0.27407, -0.30470},
      {50.0, 0.18388, 0.27709, -0.32675},
      {60.0, 0.18494, 0.28021, -0.35156},
      {70.0, 0.18611, 0.28342, -0.37915},
      {80.0, 0.18740, 0.28668, -0.40955},
      {90.0, 0.18880, 0.28997, -0.44278},
      {100.0, 0.19032, 0.29326, -0.47888},
      {125.0, 0.19462, 0.30141, -0.58204},
      {150.0, 0.19962, 0.30921, -0.70471},
      {175.0, 0.20525, 0.31647, -0.84901},
      {200.0, 0.21142, 0.32312, -1.0182},
      {225.0, 0.21807, 0.32909, -1.2168},
      {250.0, 0.22511, 0.33439, -1.4512},
      {275.0, 0.23247, 0.33904, -1.7298},
      {300.0, 0.24010, 0.34308, -2.0637},
      {325.0, 0.24702, 0.34655, -2.4681},
      {350.0, 0.25591, 0.34951, -2.9641},
      {375.0, 0.26400, 0.35200, -3.5814},
      {400.0, 0.27218, 0.35407, -4.3633},
      {425.0, 0.28039, 0.35577, -5.3762},
      {450.0, 0.28863, 0.35714, -6.7262},
      {475.0, 0.29685, 0.35823, -8.5955},
      {500.0, 0.30505, 0.35907, -11.324},
      {525.0, 0.31320, 0.35968, -15.628},
      {550.0, 0.32129, 0.36011, -23.325},
      {575.0, 0.32931, 0.36038, -40.770},
      {600.0, 0.33724, 0.36051, -116.45},
  };

  const double denominator = 1.5 - xy[0] + 6.0 * xy[1];
  if (!std::isfinite(denominator) || std::abs(denominator) < 1e-12) {
    return 5000.0f;
  }
  const double u = 2.0 * xy[0] / denominator;
  const double v = 3.0 * xy[1] / denominator;

  double lastDistance = 0.0;
  for (int index = 1; index < 31; ++index) {
    double du = 1.0;
    double dv = table[index].slope;
    const double length = std::sqrt(1.0 + dv * dv);
    du /= length;
    dv /= length;

    const double uu = u - table[index].u;
    const double vv = v - table[index].v;
    double distance = -uu * dv + vv * du;
    if (distance <= 0.0 || index == 30) {
      if (distance > 0.0) {
        distance = 0.0;
      }
      const double dt = -distance;
      const double fraction = index == 1 ? 0.0 : dt / (lastDistance + dt);
      const double reciprocal = table[index - 1].reciprocal * fraction +
                                table[index].reciprocal * (1.0 - fraction);
      return std::clamp(static_cast<float>(1.0e6 / reciprocal), 1000.0f,
                        100000.0f);
    }
    lastDistance = distance;
  }
  return 5000.0f;
}

static float calculateTemperatureInterpolationWeight(
    int illuminant1, int illuminant2, const std::array<float, 2> &whiteXy) {
  const float t1 = illuminantToTemp(illuminant1);
  const float t2 = illuminantToTemp(illuminant2);
  if (t1 <= 0.0f || t2 <= 0.0f || std::abs(t1 - t2) < 1.0f) {
    return 1.0f;
  }

  const float whiteTemp = xyCoordToTemperature(whiteXy);
  const float low = std::min(t1, t2);
  const float high = std::max(t1, t2);
  float mix;
  if (whiteTemp <= low) {
    mix = 1.0f;
  } else if (whiteTemp >= high) {
    mix = 0.0f;
  } else {
    const float invT = 1.0f / whiteTemp;
    mix = (invT - (1.0f / high)) / ((1.0f / low) - (1.0f / high));
  }
  mix = std::clamp(mix, 0.0f, 1.0f);
  return t1 > t2 ? 1.0f - mix : mix;
}

static Matrix3x3 interpolateMatrix(const Matrix3x3 &m1, const Matrix3x3 &m2,
                                   float weight) {
  Matrix3x3 result;
  for (int i = 0; i < 9; ++i) {
    result.m[i] = m1.m[i] * weight + m2.m[i] * (1.0f - weight);
  }
  return result;
}

static bool findXyzToCamera(const std::array<float, 2> &whiteXy,
                            const Matrix3x3 &colorMatrix1, bool hasColor1,
                            const Matrix3x3 &colorMatrix2, bool hasColor2,
                            int illuminant1, int illuminant2,
                            Matrix3x3 &xyzToCamera) {
  if (hasColor1 && hasColor2) {
    const float weight =
        calculateTemperatureInterpolationWeight(illuminant1, illuminant2, whiteXy);
    xyzToCamera = interpolateMatrix(colorMatrix1, colorMatrix2, weight);
    return true;
  }
  if (hasColor1) {
    xyzToCamera = colorMatrix1;
    return true;
  }
  if (hasColor2) {
    xyzToCamera = colorMatrix2;
    return true;
  }
  return false;
}

static bool neutralToXy(const std::array<float, 3> &neutral,
                        const Matrix3x3 &colorMatrix1, bool hasColor1,
                        const Matrix3x3 &colorMatrix2, bool hasColor2,
                        int illuminant1, int illuminant2,
                        std::array<float, 2> &whiteXy) {
  std::array<float, 2> lastXy = {0.3457f, 0.3585f};
  for (int pass = 0; pass < 30; ++pass) {
    Matrix3x3 xyzToCamera;
    if (!findXyzToCamera(lastXy, colorMatrix1, hasColor1, colorMatrix2,
                         hasColor2, illuminant1, illuminant2, xyzToCamera)) {
      return false;
    }
    const Matrix3x3 cameraToXyz = xyzToCamera.invert();
    const std::array<float, 3> nextXyz =
        multiplyMatrixVector(cameraToXyz, neutral);
    std::array<float, 2> nextXy;
    if (!xyzToXy(nextXyz, nextXy)) {
      return false;
    }

    if (std::abs(nextXy[0] - lastXy[0]) + std::abs(nextXy[1] - lastXy[1]) <
        1e-7f) {
      whiteXy = nextXy;
      return true;
    }
    if (pass == 29) {
      whiteXy = {(lastXy[0] + nextXy[0]) * 0.5f,
                 (lastXy[1] + nextXy[1]) * 0.5f};
      return true;
    }
    lastXy = nextXy;
  }
  whiteXy = lastXy;
  return true;
}

static float calculateRatioInterpolationWeight(int illuminant1, int illuminant2,
                                               const float wb[4]) {
  const float t1 = illuminantToTemp(illuminant1);
  const float t2 = illuminantToTemp(illuminant2);
  const float currentRatio = wb[0] / std::max(wb[2], 1e-4f);
  constexpr float rWarm = 0.5f;
  constexpr float rCool = 1.6f;
  auto getTargetRatio = [&](float temp) {
    if (temp <= 2856.0f)
      return rWarm;
    if (temp >= 6504.0f)
      return rCool;
    return rWarm + (rCool - rWarm) * (temp - 2856.0f) / (6504.0f - 2856.0f);
  };
  const float r1 = getTargetRatio(t1);
  const float r2 = getTargetRatio(t2);
  if (std::abs(r1 - r2) <= 0.01f) {
    return 0.5f;
  }
  return std::clamp((currentRatio - r2) / (r1 - r2), 0.0f, 1.0f);
}

static float calculateDngReferenceInterpolationWeight(
    int illuminant1, int illuminant2, const float wb[4],
    const Matrix3x3 &colorMatrix1, bool hasColor1,
    const Matrix3x3 &colorMatrix2, bool hasColor2) {
  if (illuminant1 == 0 || illuminant2 == 0) {
    return 0.5f;
  }

  const float green = std::max(wb[1], 1e-6f);
  const std::array<float, 3> neutral = {
      green / std::max(wb[0], 1e-6f),
      1.0f,
      green / std::max(wb[2], 1e-6f),
  };
  std::array<float, 2> whiteXy;
  if (neutralToXy(neutral, colorMatrix1, hasColor1, colorMatrix2, hasColor2,
                  illuminant1, illuminant2, whiteXy)) {
    return calculateTemperatureInterpolationWeight(illuminant1, illuminant2,
                                                   whiteXy);
  }
  return calculateRatioInterpolationWeight(illuminant1, illuminant2, wb);
}

static Matrix3x3 diagonalMatrix3x3(const std::array<float, 3> &values) {
  Matrix3x3 result;
  result.m[0] = values[0];
  result.m[4] = values[1];
  result.m[8] = values[2];
  return result;
}

static float maxVectorEntry(const std::array<float, 3> &values) {
  float result = values[0];
  result = std::max(result, values[1]);
  result = std::max(result, values[2]);
  return std::isfinite(result) ? result : 0.0f;
}

static float normalizeDngBaselineExposure(const libraw_dng_levels_t &levels) {
  constexpr float missingBaselineExposure = -999.0f;
  return std::isfinite(levels.baseline_exposure) &&
                 levels.baseline_exposure > missingBaselineExposure
             ? levels.baseline_exposure
             : 0.0f;
}

static Matrix3x3 normalizeDngColorMatrix(Matrix3x3 matrix) {
  static constexpr std::array<float, 3> pcsToXyz = {0.9642957f, 1.0f,
                                                    0.8251046f};
  const std::array<float, 3> coord = multiplyMatrixVector(matrix, pcsToXyz);
  const float maxCoord = maxVectorEntry(coord);
  if (maxCoord > 0.0f && (maxCoord < 0.99f || maxCoord > 1.01f)) {
    const float scale = 1.0f / maxCoord;
    for (float &value : matrix.m) {
      value *= scale;
    }
  }
  for (float &value : matrix.m) {
    value = std::round(value * 10000.0f) / 10000.0f;
  }
  return matrix;
}

static Matrix3x3 normalizeDngForwardMatrix(Matrix3x3 matrix) {
  static constexpr std::array<float, 3> pcsToXyz = {0.9642957f, 1.0f,
                                                    0.8251046f};
  for (int row = 0; row < 3; ++row) {
    const float rowSum = matrix.m[row * 3] + matrix.m[row * 3 + 1] +
                         matrix.m[row * 3 + 2];
    const float scale = std::abs(rowSum) > 1e-6f ? pcsToXyz[row] / rowSum : 1.0f;
    matrix.m[row * 3] *= scale;
    matrix.m[row * 3 + 1] *= scale;
    matrix.m[row * 3 + 2] *= scale;
  }
  return matrix;
}

static Matrix3x3 dngMapWhiteMatrix(const std::array<float, 2> &white1,
                                   const std::array<float, 2> &white2) {
  Matrix3x3 mb;
  const float mbValues[9] = {0.8951f,  0.2664f, -0.1614f,
                             -0.7502f, 1.7135f, 0.0367f,
                             0.0389f,  -0.0685f, 1.0296f};
  std::memcpy(mb.m, mbValues, sizeof(mbValues));

  std::array<float, 3> xyz1;
  std::array<float, 3> xyz2;
  if (!xyToXyz(white1, xyz1) || !xyToXyz(white2, xyz2)) {
    return Matrix3x3::identity();
  }
  std::array<float, 3> w1 = multiplyMatrixVector(mb, xyz1);
  std::array<float, 3> w2 = multiplyMatrixVector(mb, xyz2);
  for (int index = 0; index < 3; ++index) {
    w1[index] = std::max(w1[index], 0.0f);
    w2[index] = std::max(w2[index], 0.0f);
  }

  Matrix3x3 adaptation = diagonalMatrix3x3({
      std::clamp(w1[0] > 0.0f ? w2[0] / w1[0] : 10.0f, 0.1f, 10.0f),
      std::clamp(w1[1] > 0.0f ? w2[1] / w1[1] : 10.0f, 0.1f, 10.0f),
      std::clamp(w1[2] > 0.0f ? w2[2] / w1[2] : 10.0f, 0.1f, 10.0f),
  });
  return mb.invert().multiply(adaptation).multiply(mb);
}

struct DngSdkPreparedColor {
  float temperature1 = 5000.0f;
  float temperature2 = 5000.0f;
  Matrix3x3 colorMatrix1 = Matrix3x3::identity();
  Matrix3x3 colorMatrix2 = Matrix3x3::identity();
  Matrix3x3 forwardMatrix1;
  Matrix3x3 forwardMatrix2;
  bool hasForward1 = false;
  bool hasForward2 = false;
  Matrix3x3 cameraCalibration1 = Matrix3x3::identity();
  Matrix3x3 cameraCalibration2 = Matrix3x3::identity();
  std::array<float, 3> analogBalance = {1.0f, 1.0f, 1.0f};
};

struct DngSdkMatrixForWhite {
  Matrix3x3 colorMatrix = Matrix3x3::identity();
  Matrix3x3 forwardMatrix;
  bool hasForwardMatrix = false;
  Matrix3x3 cameraCalibration = Matrix3x3::identity();
};

static Matrix3x3 applyDngCameraCalibration(const Matrix3x3 &colorMatrix,
                                           const Matrix3x3 &cameraCalibration,
                                           const Matrix3x3 &analogMatrix) {
  return analogMatrix.multiply(cameraCalibration).multiply(colorMatrix);
}

static bool prepareDngSdkColor(const Matrix3x3 &colorMatrix1, bool hasColor1,
                               const Matrix3x3 &colorMatrix2, bool hasColor2,
                               const Matrix3x3 &forwardMatrix1,
                               bool hasForward1,
                               const Matrix3x3 &forwardMatrix2,
                               bool hasForward2, int illuminant1,
                               int illuminant2,
                               const Matrix3x3 &cameraCalibration1,
                               const Matrix3x3 &cameraCalibration2,
                               const std::array<float, 3> &analogBalance,
                               DngSdkPreparedColor &prepared) {
  Matrix3x3 matrix1 = colorMatrix1;
  Matrix3x3 matrix2 = colorMatrix2;
  int ill1 = illuminant1;
  int ill2 = illuminant2;
  bool validColor1 = hasColor1;
  bool validColor2 = hasColor2;
  const bool promoteSecond = !validColor1 && validColor2;
  Matrix3x3 calibration1 = cameraCalibration1;
  Matrix3x3 calibration2 = cameraCalibration2;

  if (!validColor1 && validColor2) {
    matrix1 = matrix2;
    calibration1 = calibration2;
    ill1 = ill2;
    validColor1 = true;
    validColor2 = false;
  }
  if (!validColor1) {
    return false;
  }

  const Matrix3x3 analogMatrix = diagonalMatrix3x3(analogBalance);
  prepared.analogBalance = analogBalance;
  prepared.temperature1 = illuminantToTemp(ill1);
  prepared.temperature2 = illuminantToTemp(ill2);
  prepared.colorMatrix1 =
      applyDngCameraCalibration(normalizeDngColorMatrix(matrix1), calibration1,
                                analogMatrix);
  prepared.cameraCalibration1 = calibration1;
  prepared.forwardMatrix1 = normalizeDngForwardMatrix(promoteSecond ? forwardMatrix2 : forwardMatrix1);
  prepared.hasForward1 = promoteSecond ? hasForward2 : hasForward1;

  if (!validColor2 || prepared.temperature1 <= 0.0f ||
      prepared.temperature2 <= 0.0f ||
      std::abs(prepared.temperature1 - prepared.temperature2) < 1e-6f) {
    prepared.temperature1 = 5000.0f;
    prepared.temperature2 = 5000.0f;
    prepared.colorMatrix2 = prepared.colorMatrix1;
    prepared.forwardMatrix2 = prepared.forwardMatrix1;
    prepared.hasForward2 = prepared.hasForward1;
    prepared.cameraCalibration2 = prepared.cameraCalibration1;
    return true;
  }

  prepared.colorMatrix2 =
      applyDngCameraCalibration(normalizeDngColorMatrix(matrix2), calibration2,
                                analogMatrix);
  prepared.cameraCalibration2 = calibration2;
  prepared.forwardMatrix2 = normalizeDngForwardMatrix(forwardMatrix2);
  prepared.hasForward2 = hasForward2;

  if (prepared.temperature1 > prepared.temperature2) {
    std::swap(prepared.temperature1, prepared.temperature2);
    std::swap(prepared.colorMatrix1, prepared.colorMatrix2);
    std::swap(prepared.forwardMatrix1, prepared.forwardMatrix2);
    std::swap(prepared.hasForward1, prepared.hasForward2);
    std::swap(prepared.cameraCalibration1, prepared.cameraCalibration2);
  }
  return true;
}

static DngSdkMatrixForWhite
dngSdkFindXyzToCamera(const DngSdkPreparedColor &prepared,
                      const std::array<float, 2> &whiteXy) {
  const float whiteTemperature = xyCoordToTemperature(whiteXy);
  float weight;
  if (whiteTemperature <= prepared.temperature1) {
    weight = 1.0f;
  } else if (whiteTemperature >= prepared.temperature2) {
    weight = 0.0f;
  } else if (std::abs(prepared.temperature1 - prepared.temperature2) < 1e-6f) {
    weight = 1.0f;
  } else {
    const float invWhite = 1.0f / whiteTemperature;
    weight = (invWhite - (1.0f / prepared.temperature2)) /
             ((1.0f / prepared.temperature1) -
              (1.0f / prepared.temperature2));
    weight = std::clamp(weight, 0.0f, 1.0f);
  }

  DngSdkMatrixForWhite result;
  result.colorMatrix =
      interpolateMatrix(prepared.colorMatrix1, prepared.colorMatrix2, weight);
  result.cameraCalibration = interpolateMatrix(prepared.cameraCalibration1,
                                               prepared.cameraCalibration2,
                                               weight);
  if (prepared.hasForward1 && prepared.hasForward2) {
    result.forwardMatrix =
        interpolateMatrix(prepared.forwardMatrix1, prepared.forwardMatrix2,
                          weight);
    result.hasForwardMatrix = true;
  } else if (prepared.hasForward1) {
    result.forwardMatrix = prepared.forwardMatrix1;
    result.hasForwardMatrix = true;
  } else if (prepared.hasForward2) {
    result.forwardMatrix = prepared.forwardMatrix2;
    result.hasForwardMatrix = true;
  }
  return result;
}

static bool dngSdkNeutralToXy(const DngSdkPreparedColor &prepared,
                              const std::array<float, 3> &neutral,
                              std::array<float, 2> &whiteXy) {
  std::array<float, 2> lastXy = {0.3457f, 0.3585f};
  for (int pass = 0; pass < 30; ++pass) {
    const DngSdkMatrixForWhite matrices =
        dngSdkFindXyzToCamera(prepared, lastXy);
    const Matrix3x3 cameraToXyz = matrices.colorMatrix.invert();
    const std::array<float, 3> nextXyz =
        multiplyMatrixVector(cameraToXyz, neutral);
    std::array<float, 2> nextXy;
    if (!xyzToXy(nextXyz, nextXy)) {
      return false;
    }
    if (std::abs(nextXy[0] - lastXy[0]) +
            std::abs(nextXy[1] - lastXy[1]) <
        1e-7f) {
      whiteXy = nextXy;
      return true;
    }
    if (pass == 29) {
      whiteXy = {(lastXy[0] + nextXy[0]) * 0.5f,
                 (lastXy[1] + nextXy[1]) * 0.5f};
      return true;
    }
    lastXy = nextXy;
  }
  whiteXy = lastXy;
  return true;
}

static bool dngSdkCameraWhiteForWhite(
    const DngSdkPreparedColor &prepared,
    const std::array<float, 2> &whiteXy,
    std::array<float, 3> &cameraWhite);

static bool dngSdkCameraToPcsForWhite(const DngSdkPreparedColor &prepared,
                                      const std::array<float, 2> &whiteXy,
                                      Matrix3x3 &cameraToPcs) {
  static constexpr std::array<float, 2> d50Xy = {0.3457f, 0.3585f};
  static constexpr std::array<float, 3> pcsToXyz = {0.9642957f, 1.0f,
                                                    0.8251046f};
  const DngSdkMatrixForWhite matrices =
      dngSdkFindXyzToCamera(prepared, whiteXy);

  Matrix3x3 pcsToCamera =
      matrices.colorMatrix.multiply(dngMapWhiteMatrix(d50Xy, whiteXy));
  const std::array<float, 3> pcsWhite =
      multiplyMatrixVector(pcsToCamera, pcsToXyz);
  const float pcsScale = 1.0f / std::max(maxVectorEntry(pcsWhite), 1e-6f);
  for (float &value : pcsToCamera.m) {
    value *= pcsScale;
  }

  if (matrices.hasForwardMatrix) {
    std::array<float, 3> cameraWhite;
    if (!dngSdkCameraWhiteForWhite(prepared, whiteXy, cameraWhite)) {
      return false;
    }
    const Matrix3x3 individualToReference =
        diagonalMatrix3x3(prepared.analogBalance)
            .multiply(matrices.cameraCalibration)
            .invert();
    const std::array<float, 3> referenceCameraWhite =
        multiplyMatrixVector(individualToReference, cameraWhite);
    const bool hasValidReferenceWhite =
        std::all_of(referenceCameraWhite.begin(), referenceCameraWhite.end(),
                    [](float value) {
                      return std::isfinite(value) && value > 1e-6f;
                    });
    if (hasValidReferenceWhite) {
      const Matrix3x3 inverseWhite = diagonalMatrix3x3({
          1.0f / referenceCameraWhite[0],
          1.0f / referenceCameraWhite[1],
          1.0f / referenceCameraWhite[2],
      });
      const Matrix3x3 forwardCameraToPcs =
          matrices.forwardMatrix.multiply(inverseWhite).multiply(
              individualToReference);
      if (hasMatrixSignal(forwardCameraToPcs)) {
        cameraToPcs = forwardCameraToPcs;
        LOGI("DNG matrix policy selected ForwardMatrix");
        return true;
      }
    }
    LOGI("DNG ForwardMatrix unusable after calibration, falling back to "
         "ColorMatrix");
  }

  cameraToPcs = pcsToCamera.invert();
  LOGI("DNG matrix policy selected ColorMatrix: hasForward=%d",
       matrices.hasForwardMatrix ? 1 : 0);
  return true;
}

static bool dngSdkCameraWhiteForWhite(
    const DngSdkPreparedColor &prepared,
    const std::array<float, 2> &whiteXy,
    std::array<float, 3> &cameraWhite) {
  std::array<float, 3> whiteXyz;
  if (!xyToXyz(whiteXy, whiteXyz)) {
    return false;
  }

  const DngSdkMatrixForWhite matrices =
      dngSdkFindXyzToCamera(prepared, whiteXy);
  cameraWhite = multiplyMatrixVector(matrices.colorMatrix, whiteXyz);
  const float scale = 1.0f / std::max(maxVectorEntry(cameraWhite), 1e-6f);
  for (float &value : cameraWhite) {
    value = std::clamp(value * scale, 0.001f, 1.0f);
    if (!std::isfinite(value)) {
      return false;
    }
  }
  return true;
}

static bool computeDngSdkCameraToPcsD50(
    const Matrix3x3 &colorMatrix1, bool hasColor1,
    const Matrix3x3 &colorMatrix2, bool hasColor2,
    const Matrix3x3 &forwardMatrix1, bool hasForward1,
    const Matrix3x3 &forwardMatrix2, bool hasForward2, int illuminant1,
    int illuminant2, const float wb[4], const Matrix3x3 &cameraCalibration1,
    const Matrix3x3 &cameraCalibration2,
    const std::array<float, 3> &analogBalance,
    Matrix3x3 &cameraToPcs,
    std::array<float, 2> *outWhiteXy = nullptr,
    std::array<float, 3> *outCameraWhite = nullptr) {
  DngSdkPreparedColor prepared;
  if (!prepareDngSdkColor(colorMatrix1, hasColor1, colorMatrix2, hasColor2,
                          forwardMatrix1, hasForward1, forwardMatrix2,
                          hasForward2, illuminant1, illuminant2,
                          cameraCalibration1, cameraCalibration2,
                          analogBalance, prepared)) {
    return false;
  }

  const float greenOdd = wb[3] > 0.0f ? wb[3] : wb[1];
  const float green = std::max((wb[1] + greenOdd) * 0.5f, 1e-6f);
  const std::array<float, 3> neutral = {
      green / std::max(wb[0], 1e-6f),
      1.0f,
      green / std::max(wb[2], 1e-6f),
  };
  std::array<float, 2> whiteXy;
  if (!dngSdkNeutralToXy(prepared, neutral, whiteXy)) {
    return false;
  }
  if (outWhiteXy) {
    *outWhiteXy = whiteXy;
  }
  if (outCameraWhite &&
      !dngSdkCameraWhiteForWhite(prepared, whiteXy, *outCameraWhite)) {
    return false;
  }
  return dngSdkCameraToPcsForWhite(prepared, whiteXy, cameraToPcs);
}

static bool computeWbFromDngAsShotWhiteXY(const LibRaw &rawProcessor,
                                          const DngRawTagInfo &rawTags,
                                          int colorCalibrationMode,
                                          float outWb[4]) {
  if (!rawTags.hasAsShotWhiteXY) {
    return false;
  }

  const std::array<float, 2> whiteXy = {
      rawTags.asShotWhiteXY[0],
      rawTags.asShotWhiteXY[1],
  };
  std::array<float, 3> whiteXyz;
  if (!xyToXyz(whiteXy, whiteXyz)) {
    return false;
  }

  Matrix3x3 colorMatrix1;
  Matrix3x3 colorMatrix2;
  Matrix3x3 forwardMatrix1;
  Matrix3x3 forwardMatrix2;
  for (int i = 0; i < 3; ++i) {
    for (int j = 0; j < 3; ++j) {
      colorMatrix1.m[i * 3 + j] =
          rawProcessor.imgdata.color.dng_color[0].colormatrix[i][j];
      colorMatrix2.m[i * 3 + j] =
          rawProcessor.imgdata.color.dng_color[1].colormatrix[i][j];
      forwardMatrix1.m[i * 3 + j] =
          rawProcessor.imgdata.color.dng_color[0].forwardmatrix[i][j];
      forwardMatrix2.m[i * 3 + j] =
          rawProcessor.imgdata.color.dng_color[1].forwardmatrix[i][j];
    }
  }

  Matrix3x3 xyzToCamera;
  int illuminant1 = rawProcessor.imgdata.color.dng_color[0].illuminant;
  int illuminant2 = rawProcessor.imgdata.color.dng_color[1].illuminant;
  const SourceCalibrationSelection selection = selectSourceCalibration(
      rawProcessor.imgdata.color.dng_color, colorMatrix1, colorMatrix2,
      illuminant1, illuminant2, forwardMatrix1, forwardMatrix2,
      colorCalibrationMode, rawProcessor.imgdata.idata.dng_version != 0);
  if (selection.useFixed) {
    // AsShotWhiteXY-derived WB must use the same replacement as the render CCM.
    memcpy(colorMatrix1.m, fixed_raw_calibration::colorMatrix1, sizeof(colorMatrix1.m));
    memcpy(colorMatrix2.m, fixed_raw_calibration::colorMatrix2, sizeof(colorMatrix2.m));
    illuminant1 = fixed_raw_calibration::illuminant1;
    illuminant2 = fixed_raw_calibration::illuminant2;
    Matrix3x3 calibration1, calibration2;
    memcpy(calibration1.m, fixed_raw_calibration::cameraCalibration1, sizeof(calibration1.m));
    memcpy(calibration2.m, fixed_raw_calibration::cameraCalibration2, sizeof(calibration2.m));
    // Apply individual-camera calibration after CM normalization, as in the render path.
    colorMatrix1 = calibration1.multiply(normalizeDngColorMatrix(colorMatrix1));
    colorMatrix2 = calibration2.multiply(normalizeDngColorMatrix(colorMatrix2));
  } else if (!selection.useSource) {
    // Without a usable ColorMatrix1 the render path has no DNG calibration either.
    return false;
  }
  const bool hasColor1 = true;
  const bool hasColor2 = selection.useFixed || selection.keepSlot2;
  if (!findXyzToCamera(
          whiteXy, colorMatrix1, hasColor1, colorMatrix2, hasColor2,
          illuminant1, illuminant2, xyzToCamera)) {
    return false;
  }

  const std::array<float, 3> cameraWhite =
      multiplyMatrixVector(xyzToCamera, whiteXyz);
  if (cameraWhite[0] <= 1e-6f || cameraWhite[1] <= 1e-6f ||
      cameraWhite[2] <= 1e-6f || !std::isfinite(cameraWhite[0]) ||
      !std::isfinite(cameraWhite[1]) || !std::isfinite(cameraWhite[2])) {
    return false;
  }

  outWb[0] = 1.0f / cameraWhite[0];
  outWb[1] = 1.0f / cameraWhite[1];
  outWb[2] = 1.0f / cameraWhite[2];
  outWb[3] = outWb[1];
  const float green = outWb[1] > 0.0f ? outWb[1] : 1.0f;
  for (int i = 0; i < 4; ++i) {
    outWb[i] /= green;
  }
  return std::isfinite(outWb[0]) && std::isfinite(outWb[1]) &&
         std::isfinite(outWb[2]) && std::isfinite(outWb[3]);
}

static Matrix3x3 computeXYZD50ToGamut(float xr, float yr, float xg, float yg,
                                      float xb, float yb, float xw, float yw) {

  Matrix3x3 mS;
  mS.m[0] = xr / yr;
  mS.m[1] = xg / yg;
  mS.m[2] = xb / yb;
  mS.m[3] = 1.0f;
  mS.m[4] = 1.0f;
  mS.m[5] = 1.0f;
  mS.m[6] = (1 - xr - yr) / yr;
  mS.m[7] = (1 - xg - yg) / yg;
  mS.m[8] = (1 - xb - yb) / yb;

  Matrix3x3 invS = mS.invert();
  float Xw = xw / yw, Yw = 1.0f, Zw = (1 - xw - yw) / yw;
  float sR = invS.m[0] * Xw + invS.m[1] * Yw + invS.m[2] * Zw;
  float sG = invS.m[3] * Xw + invS.m[4] * Yw + invS.m[5] * Zw;
  float sB = invS.m[6] * Xw + invS.m[7] * Yw + invS.m[8] * Zw;

  Matrix3x3 gamutToXYZNative;
  gamutToXYZNative.m[0] = mS.m[0] * sR;
  gamutToXYZNative.m[1] = mS.m[1] * sG;
  gamutToXYZNative.m[2] = mS.m[2] * sB;
  gamutToXYZNative.m[3] = mS.m[3] * sR;
  gamutToXYZNative.m[4] = mS.m[4] * sG;
  gamutToXYZNative.m[5] = mS.m[5] * sB;
  gamutToXYZNative.m[6] = mS.m[6] * sR;
  gamutToXYZNative.m[7] = mS.m[7] * sG;
  gamutToXYZNative.m[8] = mS.m[8] * sB;

  float BRADFORD_D65_TO_D50[9] = {1.0478112f,  0.0228866f, -0.0501270f,
                                  0.0295424f,  0.9904844f, -0.0170491f,
                                  -0.0092345f, 0.0150436f, 0.7521316f};
  Matrix3x3 bMat;
  for (int i = 0; i < 9; i++)
    bMat.m[i] = BRADFORD_D65_TO_D50[i];

  const bool isD50WhitePoint = std::abs(xw - 0.3457f) < 0.002f &&
                               std::abs(yw - 0.3585f) < 0.002f;
  Matrix3x3 gamutToXYZD50 =
      isD50WhitePoint ? gamutToXYZNative : bMat.multiply(gamutToXYZNative);
  return gamutToXYZD50.invert();
}

// LibRaw's rgb_cam maps white-balanced native camera RGB into linear sRGB
// (D65). It is not a DNG ColorMatrix: passing it through the DNG color-spec
// path applies the wrong PCS/white-point assumptions to proprietary RAWs.
static bool computeLibRawCameraToXyzD50(const LibRaw &rawProcessor,
                                        const float wb[4],
                                        Matrix3x3 &cameraToXyzD50,
                                        std::array<float, 2> *outWhiteXy = nullptr) {
  Matrix3x3 cameraToSrgb;
  // LibRaw stores cam_xyz[4][3] with camera rows and XYZ columns. The
  // cam_xyz_coeff source path multiplies it by xyz_rgb (RGB -> XYZ) to
  // derive RGB -> camera, so under this project's column-vector convention
  // cam_xyz itself is the fixed XYZ -> camera matrix.
  Matrix3x3 xyzToCamera;
  for (int row = 0; row < 3; ++row) {
    for (int col = 0; col < 3; ++col) {
      cameraToSrgb.m[row * 3 + col] =
          rawProcessor.imgdata.color.rgb_cam[row][col];
      xyzToCamera.m[row * 3 + col] =
          rawProcessor.imgdata.color.cam_xyz[row][col];
    }
  }
  // LibRaw's Nikon sRAW decoder outputs white-balanced linear sRGB.
  const bool nikonSraw =
      (rawProcessor.imgdata.color.as_shot_wb_applied & LIBRAW_ASWB_NIKON_SRAW) != 0;
  if (!hasMatrixSignal(cameraToSrgb) ||
      (!nikonSraw && !hasMatrixSignal(xyzToCamera))) {
    return false;
  }

  const float red = wb[0] > 0.0f && std::isfinite(wb[0]) ? wb[0] : 1.0f;
  const float greenEven =
      wb[1] > 0.0f && std::isfinite(wb[1]) ? wb[1] : 1.0f;
  const float greenOdd =
      wb[3] > 0.0f && std::isfinite(wb[3]) ? wb[3] : greenEven;
  const float blue = wb[2] > 0.0f && std::isfinite(wb[2]) ? wb[2] : 1.0f;
  const Matrix3x3 wbMatrix =
      diagonalMatrix3x3({red, (greenEven + greenOdd) * 0.5f, blue});
  if (outWhiteXy && nikonSraw) {
    *outWhiteXy = {0.3127f, 0.3290f};
  } else if (outWhiteXy) {
    const float green = std::max((greenEven + greenOdd) * 0.5f, 1e-6f);
    const std::array<float, 3> cameraNeutral = {
        green / std::max(red, 1e-6f),
        1.0f,
        green / std::max(blue, 1e-6f),
    };
    const std::array<float, 3> whiteXyz =
        multiplyMatrixVector(xyzToCamera.invert(), cameraNeutral);
    if (!xyzToXy(whiteXyz, *outWhiteXy)) {
      return false;
    }
  }

  Matrix3x3 srgbToXyzD65;
  const float srgbToXyzD65Values[9] = {
      0.4124564f, 0.3575761f, 0.1804375f,
      0.2126729f, 0.7151522f, 0.0721750f,
      0.0193339f, 0.1191920f, 0.9503041f,
  };
  memcpy(srgbToXyzD65.m, srgbToXyzD65Values, sizeof(srgbToXyzD65Values));

  Matrix3x3 d65ToD50;
  const float d65ToD50Values[9] = {
      1.0478112f,  0.0228866f, -0.0501270f,
      0.0295424f,  0.9904844f, -0.0170491f,
      -0.0092345f, 0.0150436f, 0.7521316f,
  };
  memcpy(d65ToD50.m, d65ToD50Values, sizeof(d65ToD50Values));

  cameraToXyzD50 = d65ToD50.multiply(srgbToXyzD65)
                       .multiply(cameraToSrgb)
                       .multiply(wbMatrix);
  for (float value : cameraToXyzD50.m) {
    if (!std::isfinite(value)) {
      return false;
    }
  }
  return true;
}

static unsigned char mapCfaPatternToLibRaw(int cfaPattern) {
  switch (cfaPattern) {
  case 0:
  case 4:
  case 8:
    return LIBRAW_OPENBAYER_RGGB;
  case 1:
  case 5:
  case 9:
    return LIBRAW_OPENBAYER_GRBG;
  case 2:
  case 6:
  case 10:
    return LIBRAW_OPENBAYER_GBRG;
  case 3:
  case 7:
  case 11:
    return LIBRAW_OPENBAYER_BGGR;
  default:
    return 0;
  }
}

extern "C" {

/**
 * 带有保存到本地文件的 JPG 压缩版本的 processToBitmap
 */
JNIEXPORT jboolean JNICALL
Java_com_hinnka_mycamera_utils_YuvProcessor_processToFile(
    JNIEnv *env, jobject /* this */, jobject yBuffer, jobject uBuffer,
    jobject vBuffer, jint width, jint height, jint yRowStride, jint uvRowStride,
    jint uvPixelStride, jint rotation, jint format, jstring outputPath) {

  const char *path = env->GetStringUTFChars(outputPath, nullptr);

  auto *yData = static_cast<uint8_t *>(env->GetDirectBufferAddress(yBuffer));
  auto *uData = static_cast<uint8_t *>(env->GetDirectBufferAddress(uBuffer));
  auto *vData = static_cast<uint8_t *>(env->GetDirectBufferAddress(vBuffer));

  if (yData == nullptr || uData == nullptr || vData == nullptr) {
    LOGE("Failed to get buffer addresses");
    env->ReleaseStringUTFChars(outputPath, path);
    return JNI_FALSE;
  }

  bool isP010 = (format == 0x36);
  int rotatedWidth = (rotation == 90 || rotation == 270) ? height : width;
  int rotatedHeight = (rotation == 90 || rotation == 270) ? width : height;

  std::vector<uint8_t> yDest(rotatedWidth * rotatedHeight);
  std::vector<uint8_t> uDest((rotatedWidth / 2) * (rotatedHeight / 2));
  std::vector<uint8_t> vDest((rotatedWidth / 2) * (rotatedHeight / 2));

#pragma omp parallel for num_threads(4)
  for (int y = 0; y < rotatedHeight; y++) {
    for (int x = 0; x < rotatedWidth; x++) {
      int sx, sy;
      if (rotation == 90) {
        sx = y;
        sy = height - 1 - x;
      } else if (rotation == 180) {
        sx = width - 1 - x;
        sy = height - 1 - y;
      } else if (rotation == 270) {
        sx = width - 1 - y;
        sy = x;
      } else { // 0
        sx = x;
        sy = y;
      }

      if (isP010) {
        yDest[y * rotatedWidth + x] =
            readValue<uint16_t>(yData + sy * yRowStride + sx * 2, false) >> 8;
      } else {
        yDest[y * rotatedWidth + x] = yData[sy * yRowStride + sx];
      }
    }
  }

#pragma omp parallel for num_threads(4)
  for (int y = 0; y < rotatedHeight / 2; y++) {
    for (int x = 0; x < rotatedWidth / 2; x++) {
      int rx = x * 2;
      int ry = y * 2;
      int sx, sy;
      if (rotation == 90) {
        sx = ry;
        sy = height - 1 - rx;
      } else if (rotation == 180) {
        sx = width - 1 - rx;
        sy = height - 1 - ry;
      } else if (rotation == 270) {
        sx = width - 1 - ry;
        sy = rx;
      } else { // 0
        sx = rx;
        sy = ry;
      }

      int uv_sx = sx / 2;
      int uv_sy = sy / 2;

      if (isP010) {
        uDest[y * (rotatedWidth / 2) + x] =
            readValue<uint16_t>(
                uData + uv_sy * uvRowStride + uv_sx * uvPixelStride, false) >>
            8;
        vDest[y * (rotatedWidth / 2) + x] =
            readValue<uint16_t>(
                vData + uv_sy * uvRowStride + uv_sx * uvPixelStride, false) >>
            8;
      } else {
        uDest[y * (rotatedWidth / 2) + x] =
            uData[uv_sy * uvRowStride + uv_sx * uvPixelStride];
        vDest[y * (rotatedWidth / 2) + x] =
            vData[uv_sy * uvRowStride + uv_sx * uvPixelStride];
      }
    }
  }

  tjhandle tjInstance = tj3Init(TJINIT_COMPRESS);
  if (!tjInstance) {
    LOGE("Failed to init turbojpeg: %s", tj3GetErrorStr(nullptr));
    env->ReleaseStringUTFChars(outputPath, path);
    return JNI_FALSE;
  }

  tj3Set(tjInstance, TJPARAM_QUALITY, 90);
  tj3Set(tjInstance, TJPARAM_SUBSAMP, TJSAMP_420);

  const unsigned char *srcPlanes[3] = {yDest.data(), uDest.data(),
                                       vDest.data()};
  int strides[3] = {rotatedWidth, rotatedWidth / 2, rotatedWidth / 2};

  unsigned char *jpegBuf = nullptr;
  size_t jpegSize = 0;

  if (tj3CompressFromYUVPlanes8(tjInstance, srcPlanes, rotatedWidth, strides,
                                rotatedHeight, &jpegBuf, &jpegSize) < 0) {
    LOGE("Failed to compress turbojpeg: %s", tj3GetErrorStr(tjInstance));
    tj3Destroy(tjInstance);
    env->ReleaseStringUTFChars(outputPath, path);
    return JNI_FALSE;
  }

  FILE *file = fopen(path, "wb");
  if (!file) {
    LOGE("Failed to open file for writing: %s", path);
    tj3Free(jpegBuf);
    tj3Destroy(tjInstance);
    env->ReleaseStringUTFChars(outputPath, path);
    return JNI_FALSE;
  }
  fwrite(jpegBuf, 1, jpegSize, file);
  fclose(file);

  tj3Free(jpegBuf);
  tj3Destroy(tjInstance);
  env->ReleaseStringUTFChars(outputPath, path);
  return JNI_TRUE;
}

/**
 * 仅处理预览：旋转、裁切，并输出为 8-bit Bitmap
 */
JNIEXPORT void JNICALL
Java_com_hinnka_mycamera_utils_YuvProcessor_processToBitmap(
    JNIEnv *env, jobject /* this */, jobject yBuffer, jobject uBuffer,
    jobject vBuffer, jint width, jint height, jint yRowStride, jint uvRowStride,
    jint uvPixelStride, jint rotation, jint targetWR, jint targetHR,
    jint format, jobject outBitmap8) {

  void *bitmapPixels;
  if (AndroidBitmap_lockPixels(env, outBitmap8, &bitmapPixels) < 0) {
    LOGE("Failed to lock bitmap pixels");
    return;
  }
  auto *ptr8 = static_cast<uint32_t *>(bitmapPixels);

  AndroidBitmapInfo info;
  AndroidBitmap_getInfo(env, outBitmap8, &info);

  auto *yData = static_cast<uint8_t *>(env->GetDirectBufferAddress(yBuffer));
  auto *uData = static_cast<uint8_t *>(env->GetDirectBufferAddress(uBuffer));
  auto *vData = static_cast<uint8_t *>(env->GetDirectBufferAddress(vBuffer));

  if (yData == nullptr || uData == nullptr || vData == nullptr) {
    LOGE("Failed to get buffer addresses");
    AndroidBitmap_unlockPixels(env, outBitmap8);
    return;
  }

  bool isP010 = (format == 0x36);
  int rotatedWidth = (rotation == 90 || rotation == 270) ? height : width;
  int rotatedHeight = (rotation == 90 || rotation == 270) ? width : height;

  // === 裁切计算 ===
  bool currentIsLandscape = (rotatedWidth >= rotatedHeight);
  int tw, th;
  if (currentIsLandscape) {
    tw = (targetWR >= targetHR) ? targetWR : targetHR;
    th = (targetWR >= targetHR) ? targetHR : targetWR;
  } else {
    tw = (targetWR >= targetHR) ? targetHR : targetWR;
    th = (targetWR >= targetHR) ? targetWR : targetHR;
  }

  int finalWidth, finalHeight;
  if ((long long)rotatedWidth * th > (long long)tw * rotatedHeight) {
    finalHeight = (rotatedHeight / 2) * 2;
    finalWidth = (int)(((long long)finalHeight * tw / th) / 2) * 2;
  } else {
    finalWidth = (rotatedWidth / 2) * 2;
    finalHeight = (int)(((long long)finalWidth * th / tw) / 2) * 2;
  }

  // 匹配 Bitmap 尺寸
  finalWidth = std::min(finalWidth, (int)info.width);
  finalHeight = std::min(finalHeight, (int)info.height);

  int cropX = ((rotatedWidth - finalWidth) / 4) * 2;
  int cropY = ((rotatedHeight - finalHeight) / 4) * 2;

  int stride = info.stride / 4;

#pragma omp parallel for num_threads(4)
  for (int y = 0; y < finalHeight; y++) {
    for (int x = 0; x < finalWidth; x++) {
      int rx = x + cropX;
      int ry = y + cropY;
      int sx, sy;
      if (rotation == 90) {
        sx = ry;
        sy = height - 1 - rx;
      } else if (rotation == 180) {
        sx = width - 1 - rx;
        sy = height - 1 - ry;
      } else if (rotation == 270) {
        sx = width - 1 - ry;
        sy = rx;
      } else { // 0
        sx = rx;
        sy = ry;
      }

      float Y_val, U_val, V_val;
      if (isP010) {
        Y_val = (float)readValue<uint16_t>(yData + sy * yRowStride + sx * 2,
                                           false) /
                65535.0f;
        int uv_sx = sx / 2;
        int uv_sy = sy / 2;
        U_val =
            (static_cast<float>(readValue<uint16_t>(
                 uData + uv_sy * uvRowStride + uv_sx * uvPixelStride, false)) -
             32768.0f) /
            65535.0f;
        V_val =
            (static_cast<float>(readValue<uint16_t>(
                 vData + uv_sy * uvRowStride + uv_sx * uvPixelStride, false)) -
             32768.0f) /
            65535.0f;
      } else {
        Y_val = (float)yData[sy * yRowStride + sx] / 255.0f;
        int uv_sx = sx / 2;
        int uv_sy = sy / 2;
        U_val = (static_cast<float>(
                     uData[uv_sy * uvRowStride + uv_sx * uvPixelStride]) -
                 128.0f) /
                255.0f;
        V_val = (static_cast<float>(
                     vData[uv_sy * uvRowStride + uv_sx * uvPixelStride]) -
                 128.0f) /
                255.0f;
      }

      float R, G, B;
      if (isP010) {
        R = Y_val + 1.4746f * V_val;
        G = Y_val - 0.16455f * U_val - 0.57135f * V_val;
        B = Y_val + 1.8814f * U_val;
      } else {
        R = Y_val + 1.402f * V_val;
        G = Y_val - 0.344136f * U_val - 0.714136f * V_val;
        B = Y_val + 1.772f * U_val;
      }

      uint32_t r8 =
          static_cast<uint32_t>(std::max(0.0f, std::min(1.0f, R)) * 255.0f);
      uint32_t g8 =
          static_cast<uint32_t>(std::max(0.0f, std::min(1.0f, G)) * 255.0f);
      uint32_t b8 =
          static_cast<uint32_t>(std::max(0.0f, std::min(1.0f, B)) * 255.0f);
      ptr8[y * stride + x] = (255u << 24) | (b8 << 16) | (g8 << 8) | r8;
    }
  }

  AndroidBitmap_unlockPixels(env, outBitmap8);
}

struct ExifData {
  int iso = 0;
  float noiseProfile[8] = {0, 0, 0, 0, 0, 0, 0, 0};
  bool hasNoiseProfile = false;
  int subjectLocation[4] = {0, 0, 0, 0};
  int subjectLocationLen = 0;
  int rotation = 0;
  SonyLensCorrectionTags sonyLensCorrection;
};

static int sget2(unsigned int ord, LibRaw_abstract_datastream *stream) {
  if (!stream)
    return 0;
  unsigned char s[2];
  if (stream->read(s, 1, 2) != 2)
    return 0;
  if (ord == 0x4d4d) // MM (Big Endian)
    return s[0] << 8 | s[1];
  else // II (Little Endian)
    return s[1] << 8 | s[0];
}

static int sget4(unsigned int ord, LibRaw_abstract_datastream *stream) {
  if (!stream)
    return 0;
  unsigned char s[4];
  if (stream->read(s, 1, 4) != 4)
    return 0;
  if (ord == 0x4d4d) // MM (Big Endian)
    return (s[0] << 24) | (s[1] << 16) | (s[2] << 8) | s[3];
  else // II (Little Endian)
    return (s[3] << 24) | (s[2] << 16) | (s[1] << 8) | s[0];
}

struct DngCfaInfo {
  int repeatRows = 0;
  int repeatCols = 0;
  std::array<unsigned char, 64> pattern{};
  int patternLen = 0;
  std::array<unsigned char, 4> planeColor{{0, 1, 2, 3}};
  int planeColorLen = 0;
};

static uint16_t tiffReadU16(const unsigned char *data, bool littleEndian) {
  if (littleEndian)
    return static_cast<uint16_t>(data[0] | (data[1] << 8));
  return static_cast<uint16_t>((data[0] << 8) | data[1]);
}

static uint32_t tiffReadU32(const unsigned char *data, bool littleEndian) {
  if (littleEndian) {
    return static_cast<uint32_t>(data[0]) |
           (static_cast<uint32_t>(data[1]) << 8) |
           (static_cast<uint32_t>(data[2]) << 16) |
           (static_cast<uint32_t>(data[3]) << 24);
  }
  return (static_cast<uint32_t>(data[0]) << 24) |
         (static_cast<uint32_t>(data[1]) << 16) |
         (static_cast<uint32_t>(data[2]) << 8) |
         static_cast<uint32_t>(data[3]);
}

static uint64_t tiffReadU64(const unsigned char *data, bool littleEndian) {
  uint64_t value = 0;
  if (littleEndian) {
    for (int i = 7; i >= 0; --i) {
      value = (value << 8) | data[i];
    }
  } else {
    for (int i = 0; i < 8; ++i) {
      value = (value << 8) | data[i];
    }
  }
  return value;
}

static int16_t tiffReadI16(const unsigned char *data, bool littleEndian) {
  return static_cast<int16_t>(tiffReadU16(data, littleEndian));
}

static int32_t tiffReadI32(const unsigned char *data, bool littleEndian) {
  return static_cast<int32_t>(tiffReadU32(data, littleEndian));
}

static bool tiffReadAt(std::ifstream &file, uint32_t offset, unsigned char *dst,
                       size_t size) {
  file.seekg(static_cast<std::streamoff>(offset), std::ios::beg);
  if (!file.good())
    return false;
  file.read(reinterpret_cast<char *>(dst), static_cast<std::streamsize>(size));
  return file.gcount() == static_cast<std::streamsize>(size);
}

static int tiffTypeSize(uint16_t type) {
  switch (type) {
  case 1:  // BYTE
  case 2:  // ASCII
  case 6:  // SBYTE
  case 7:  // UNDEFINED
    return 1;
  case 3:  // SHORT
  case 8:  // SSHORT
    return 2;
  case 4:  // LONG
  case 9:  // SLONG
  case 11: // FLOAT
    return 4;
  case 5:  // RATIONAL
  case 10: // SRATIONAL
  case 12: // DOUBLE
    return 8;
  default:
    return 0;
  }
}

static bool tiffEntryData(std::ifstream &file, const unsigned char entry[12],
                          bool littleEndian, uint16_t type, uint32_t count,
                          std::vector<unsigned char> &out) {
  const int typeSize = tiffTypeSize(type);
  if (typeSize <= 0 || count == 0)
    return false;
  const uint64_t byteCount = static_cast<uint64_t>(typeSize) * count;
  if (byteCount > 1024 * 1024)
    return false;

  out.assign(static_cast<size_t>(byteCount), 0);
  if (byteCount <= 4) {
    memcpy(out.data(), entry + 8, static_cast<size_t>(byteCount));
    return true;
  }

  const uint32_t offset = tiffReadU32(entry + 8, littleEndian);
  return tiffReadAt(file, offset, out.data(), out.size());
}

static int tiffReadValueAt(const std::vector<unsigned char> &data, uint16_t type,
                           uint32_t index, bool littleEndian) {
  const int typeSize = tiffTypeSize(type);
  const size_t offset = static_cast<size_t>(index) * static_cast<size_t>(typeSize);
  if (typeSize <= 0 || offset + static_cast<size_t>(typeSize) > data.size())
    return 0;
  if (type == 3 || type == 8)
    return tiffReadU16(data.data() + offset, littleEndian);
  if (type == 4 || type == 9)
    return static_cast<int>(tiffReadU32(data.data() + offset, littleEndian));
  return data[offset];
}

static double tiffReadRealAt(const std::vector<unsigned char> &data, uint16_t type,
                             uint32_t index, bool littleEndian) {
  const int typeSize = tiffTypeSize(type);
  const size_t offset = static_cast<size_t>(index) * static_cast<size_t>(typeSize);
  if (typeSize <= 0 || offset + static_cast<size_t>(typeSize) > data.size())
    return 0.0;
  const unsigned char *ptr = data.data() + offset;
  switch (type) {
  case 3:
    return static_cast<double>(tiffReadU16(ptr, littleEndian));
  case 4:
    return static_cast<double>(tiffReadU32(ptr, littleEndian));
  case 5: {
    const uint32_t num = tiffReadU32(ptr, littleEndian);
    const uint32_t den = tiffReadU32(ptr + 4, littleEndian);
    return den == 0 ? 0.0 : static_cast<double>(num) / static_cast<double>(den);
  }
  case 8:
    return static_cast<double>(tiffReadI16(ptr, littleEndian));
  case 9:
    return static_cast<double>(tiffReadI32(ptr, littleEndian));
  case 10: {
    const int32_t num = tiffReadI32(ptr, littleEndian);
    const int32_t den = tiffReadI32(ptr + 4, littleEndian);
    return den == 0 ? 0.0 : static_cast<double>(num) / static_cast<double>(den);
  }
  case 11: {
    const uint32_t bits = tiffReadU32(ptr, littleEndian);
    float value;
    memcpy(&value, &bits, sizeof(value));
    return static_cast<double>(value);
  }
  case 12: {
    const uint64_t bits = tiffReadU64(ptr, littleEndian);
    double value;
    memcpy(&value, &bits, sizeof(value));
    return value;
  }
  default:
    return static_cast<double>(tiffReadValueAt(data, type, index, littleEndian));
  }
}

static void parseDngCfaIfd(std::ifstream &file, bool littleEndian,
                           uint32_t ifdOffset, DngCfaInfo &info, int depth) {
  if (ifdOffset == 0 || depth > 8)
    return;

  unsigned char countBytes[2];
  if (!tiffReadAt(file, ifdOffset, countBytes, sizeof(countBytes)))
    return;
  const uint16_t entryCount = tiffReadU16(countBytes, littleEndian);
  if (entryCount == 0 || entryCount > 1024)
    return;

  std::vector<uint32_t> childIfds;
  for (uint16_t entryIndex = 0; entryIndex < entryCount; ++entryIndex) {
    unsigned char entry[12];
    const uint32_t entryOffset =
        ifdOffset + 2u + static_cast<uint32_t>(entryIndex) * 12u;
    if (!tiffReadAt(file, entryOffset, entry, sizeof(entry)))
      return;

    const uint16_t tag = tiffReadU16(entry, littleEndian);
    const uint16_t type = tiffReadU16(entry + 2, littleEndian);
    const uint32_t count = tiffReadU32(entry + 4, littleEndian);
    std::vector<unsigned char> data;

    if (tag == 0x828d && type == 3 && count >= 2 &&
        tiffEntryData(file, entry, littleEndian, type, count, data)) {
      info.repeatRows = tiffReadValueAt(data, type, 0, littleEndian);
      info.repeatCols = tiffReadValueAt(data, type, 1, littleEndian);
    } else if (tag == 0x828e && count > 0 &&
               tiffEntryData(file, entry, littleEndian, type, count, data)) {
      info.patternLen = static_cast<int>(
          std::min<uint32_t>(count, static_cast<uint32_t>(info.pattern.size())));
      for (int i = 0; i < info.patternLen; ++i)
        info.pattern[i] = static_cast<unsigned char>(
            tiffReadValueAt(data, type, static_cast<uint32_t>(i), littleEndian));
    } else if (tag == 0xc616 && count > 0 &&
               tiffEntryData(file, entry, littleEndian, type, count, data)) {
      info.planeColorLen = static_cast<int>(
          std::min<uint32_t>(count, static_cast<uint32_t>(info.planeColor.size())));
      for (int i = 0; i < info.planeColorLen; ++i)
        info.planeColor[i] = static_cast<unsigned char>(
            tiffReadValueAt(data, type, static_cast<uint32_t>(i), littleEndian));
    } else if (tag == 0x014a &&
               tiffEntryData(file, entry, littleEndian, type, count, data)) {
      const uint32_t childCount =
          std::min<uint32_t>(count, static_cast<uint32_t>(data.size() / std::max(1, tiffTypeSize(type))));
      for (uint32_t i = 0; i < childCount && i < 16; ++i) {
        const int offset = tiffReadValueAt(data, type, i, littleEndian);
        if (offset > 0)
          childIfds.push_back(static_cast<uint32_t>(offset));
      }
    }
  }

  unsigned char nextBytes[4];
  const uint32_t nextOffsetPos = ifdOffset + 2u + static_cast<uint32_t>(entryCount) * 12u;
  if (tiffReadAt(file, nextOffsetPos, nextBytes, sizeof(nextBytes))) {
    const uint32_t nextIfd = tiffReadU32(nextBytes, littleEndian);
    if (nextIfd != 0)
      childIfds.push_back(nextIfd);
  }

  for (uint32_t child : childIfds)
    parseDngCfaIfd(file, littleEndian, child, info, depth + 1);
}

static bool parseDngCfaInfo(const char *path, DngCfaInfo &info) {
  if (!path)
    return false;
  std::ifstream file(path, std::ios::binary);
  if (!file)
    return false;

  unsigned char header[8];
  if (!tiffReadAt(file, 0, header, sizeof(header)))
    return false;
  const bool littleEndian = header[0] == 'I' && header[1] == 'I';
  const bool bigEndian = header[0] == 'M' && header[1] == 'M';
  if (!littleEndian && !bigEndian)
    return false;
  if (tiffReadU16(header + 2, littleEndian) != 42)
    return false;

  const uint32_t firstIfd = tiffReadU32(header + 4, littleEndian);
  parseDngCfaIfd(file, littleEndian, firstIfd, info, 0);
  return info.repeatRows > 0 && info.repeatCols > 0 && info.patternLen > 0;
}

static uint32_t dngOpcodeReadU32(const unsigned char *p) {
  return (static_cast<uint32_t>(p[0]) << 24) |
         (static_cast<uint32_t>(p[1]) << 16) |
         (static_cast<uint32_t>(p[2]) << 8) |
         static_cast<uint32_t>(p[3]);
}

static double dngOpcodeReadDouble(const unsigned char *p) {
  const uint64_t bits = (static_cast<uint64_t>(p[0]) << 56) |
                        (static_cast<uint64_t>(p[1]) << 48) |
                        (static_cast<uint64_t>(p[2]) << 40) |
                        (static_cast<uint64_t>(p[3]) << 32) |
                        (static_cast<uint64_t>(p[4]) << 24) |
                        (static_cast<uint64_t>(p[5]) << 16) |
                        (static_cast<uint64_t>(p[6]) << 8) |
                        static_cast<uint64_t>(p[7]);
  double value;
  memcpy(&value, &bits, sizeof(value));
  return value;
}

static void parseDngOpcodeList(const std::vector<unsigned char> &data,
                               DngRawTagInfo &info, int opcodeStage) {
  if (data.size() < 4)
    return;
  const uint32_t count = std::min<uint32_t>(dngOpcodeReadU32(data.data()), 1024);
  size_t offset = 4;
  for (uint32_t index = 0; index < count; ++index) {
    if (offset + 16 > data.size())
      return;
    const uint32_t id = dngOpcodeReadU32(data.data() + offset);
    const uint32_t flags = dngOpcodeReadU32(data.data() + offset + 8);
    const uint32_t payloadSize = dngOpcodeReadU32(data.data() + offset + 12);
    offset += 16;
    if (payloadSize > data.size() - offset)
      return;
    if (opcodeStage == 2 && id == 5 && payloadSize >= 12) {
      const unsigned char *payload = data.data() + offset;
      const uint32_t bayerPhase = dngOpcodeReadU32(payload);
      const uint32_t pointCount = dngOpcodeReadU32(payload + 4);
      const uint32_t rectCount = dngOpcodeReadU32(payload + 8);
      const uint64_t expectedSize = 12ull + 8ull * pointCount + 16ull * rectCount;
      if (bayerPhase <= 3 && expectedSize == payloadSize &&
          (pointCount > 0 || rectCount > 0)) {
        info.hasFixBadPixelsList = true;
        LOGI("DNG FixBadPixelsList: phase=%u points=%u rects=%u",
             bayerPhase, pointCount, rectCount);
      } else {
        LOGW("Ignoring malformed DNG FixBadPixelsList: phase=%u points=%u rects=%u payload=%u expected=%llu",
             bayerPhase, pointCount, rectCount, payloadSize,
             static_cast<unsigned long long>(expectedSize));
      }
    } else if (opcodeStage == 3 && id == 1 && payloadSize >= 68) {
      const unsigned char *payload = data.data() + offset;
      const uint32_t planes = dngOpcodeReadU32(payload);
      const uint32_t expectedPayload =
          4u + planes * kDngWarpRectilinearPlaneCoefficients * 8u + 16u;
      if ((planes == 1 || planes == kDngWarpRectilinearPlanes) &&
          payloadSize == expectedPayload) {
        std::vector<float> warp(kDngWarpRectilinearRecordFloats);
        bool valid = true;
        for (int plane = 0; plane < kDngWarpRectilinearPlanes; ++plane) {
          // DNG SDK: planes beyond the opcode's plane count reuse its last plane.
          const uint32_t sourcePlane = std::min<uint32_t>(plane, planes - 1);
          for (int i = 0; i < kDngWarpRectilinearPlaneCoefficients; ++i) {
            const double value = dngOpcodeReadDouble(
                payload + 4 + (sourcePlane * kDngWarpRectilinearPlaneCoefficients + i) * 8);
            valid = valid && std::isfinite(value);
            warp[plane * kDngWarpRectilinearPlaneCoefficients + i] = static_cast<float>(value);
          }
        }
        for (int i = 0; i < 2; ++i) {
          const double value = dngOpcodeReadDouble(
              payload + 4 + planes * kDngWarpRectilinearPlaneCoefficients * 8 + i * 8);
          valid = valid && std::isfinite(value);
          warp[kDngWarpRectilinearCenterOffset + i] = static_cast<float>(value);
        }
        if (valid) {
          info.warpRectilinear.insert(info.warpRectilinear.end(), warp.begin(), warp.end());
          info.warpRectilinearFlags.push_back(static_cast<int>(flags));
        }
      }
    }
    offset += payloadSize;
  }
}

static void parseDngRawTagIfd(std::ifstream &file, bool littleEndian,
                              uint32_t ifdOffset, DngRawTagInfo &info, int depth,
                              uint64_t linearRawOffset) {
  if (ifdOffset == 0 || depth > 8)
    return;

  unsigned char countBytes[2];
  if (!tiffReadAt(file, ifdOffset, countBytes, sizeof(countBytes)))
    return;
  const uint16_t entryCount = tiffReadU16(countBytes, littleEndian);
  if (entryCount == 0 || entryCount > 1024)
    return;

  std::vector<uint32_t> childIfds;
  DngBlackLevelTags ifdLevels;
  DngBlackLevelTags &levels = linearRawOffset != 0 ? ifdLevels : info;
  bool matchesLinearRawIfd = false;
  for (uint16_t entryIndex = 0; entryIndex < entryCount; ++entryIndex) {
    unsigned char entry[12];
    const uint32_t entryOffset =
        ifdOffset + 2u + static_cast<uint32_t>(entryIndex) * 12u;
    if (!tiffReadAt(file, entryOffset, entry, sizeof(entry)))
      return;

    const uint16_t tag = tiffReadU16(entry, littleEndian);
    const uint16_t type = tiffReadU16(entry + 2, littleEndian);
    const uint32_t count = tiffReadU32(entry + 4, littleEndian);
    std::vector<unsigned char> data;

    if ((tag == 0xc741 || tag == 0xc74e) && count > 0 &&
        tiffEntryData(file, entry, littleEndian, type, count, data)) {
      parseDngOpcodeList(data, info, tag == 0xc741 ? 2 : 3);
    } else if (tag == 0xc68d && count >= 4 &&
        tiffEntryData(file, entry, littleEndian, type, count, data)) {
      info.hasActiveArea = true;
      for (int i = 0; i < 4; ++i) {
        info.activeArea[i] = tiffReadValueAt(data, type, static_cast<uint32_t>(i), littleEndian);
      }
    } else if (tag == 0xc61f && count >= 2 &&
               tiffEntryData(file, entry, littleEndian, type, count, data)) {
      const double originH = tiffReadRealAt(data, type, 0, littleEndian);
      const double originV = tiffReadRealAt(data, type, 1, littleEndian);
      if (std::isfinite(originH) && std::isfinite(originV)) {
        info.hasDefaultCropOrigin = true;
        info.defaultCropOrigin[0] = originH;
        info.defaultCropOrigin[1] = originV;
      }
    } else if (tag == 0xc620 && count >= 2 &&
               tiffEntryData(file, entry, littleEndian, type, count, data)) {
      const double sizeH = tiffReadRealAt(data, type, 0, littleEndian);
      const double sizeV = tiffReadRealAt(data, type, 1, littleEndian);
      if (std::isfinite(sizeH) && std::isfinite(sizeV)) {
        info.hasDefaultCropSize = true;
        info.defaultCropSize[0] = sizeH;
        info.defaultCropSize[1] = sizeV;
      }
    } else if (tag == 0xc68e && count >= 4 &&
               tiffEntryData(file, entry, littleEndian, type, count, data)) {
      info.maskedAreaCount = static_cast<int>(count / 4);
    } else if (linearRawOffset != 0 && (tag == tcStripOffsets || tag == tcTileOffsets) &&
               (type == ttShort || type == ttLong) && count > 0) {
      const uint32_t value = tiffReadU32(entry + 8, littleEndian);
      // LibRaw's data_offset points to the tile offset array for multiple tiles,
      // and to the first image data byte for strips and single tiles.
      if (tag == tcStripOffsets && count > 4u / tiffTypeSize(type)) {
        unsigned char firstOffset[4];
        matchesLinearRawIfd = tiffReadAt(file, value, firstOffset, sizeof(firstOffset)) &&
            tiffReadU32(firstOffset, littleEndian) == linearRawOffset;
      } else {
        matchesLinearRawIfd = value == linearRawOffset;
      }
    } else if (tag == tcBlackLevelRepeatDim && count >= 2 &&
               (linearRawOffset == 0 || type == ttShort) &&
               tiffEntryData(file, entry, littleEndian, type, count, data)) {
      levels.blackRepeatRows = tiffReadValueAt(data, type, 0, littleEndian);
      levels.blackRepeatCols = tiffReadValueAt(data, type, 1, littleEndian);
    } else if (tag == tcBlackLevel && count > 0 &&
               (linearRawOffset == 0 || type == ttShort || type == ttLong || type == ttRational) &&
               tiffEntryData(file, entry, littleEndian, type, count, data)) {
      const uint32_t maxCount = linearRawOffset != 0 ? kMaxBlackPattern * kMaxBlackPattern * 4 : 64;
      const uint32_t safeCount = std::min(count, maxCount);
      levels.blackLevel.resize(safeCount);
      for (uint32_t i = 0; i < safeCount; ++i) {
        levels.blackLevel[i] = tiffReadRealAt(data, type, i, littleEndian);
      }
    } else if (tag == tcBlackLevelDeltaH && count > 0 &&
               (linearRawOffset == 0 || type == ttSRational) &&
               tiffEntryData(file, entry, littleEndian, type, count, data)) {
      levels.blackDeltaH.resize(count);
      for (uint32_t i = 0; i < count; ++i) {
        levels.blackDeltaH[i] = tiffReadRealAt(data, type, i, littleEndian);
      }
    } else if (tag == tcBlackLevelDeltaV && count > 0 &&
               (linearRawOffset == 0 || type == ttSRational) &&
               tiffEntryData(file, entry, littleEndian, type, count, data)) {
      levels.blackDeltaV.resize(count);
      for (uint32_t i = 0; i < count; ++i) {
        levels.blackDeltaV[i] = tiffReadRealAt(data, type, i, littleEndian);
      }
    } else if (linearRawOffset != 0 && tag == tcWhiteLevel &&
               (type == ttShort || type == ttLong) &&
               tiffEntryData(file, entry, littleEndian, type, count, data)) {
      for (uint32_t i = 0; i < std::min<uint32_t>(count, levels.whiteLevel.size()); ++i) {
        levels.whiteLevel[i] = tiffReadRealAt(data, type, i, littleEndian);
      }
    } else if (tag == 0xc629 && count >= 2 &&
               tiffEntryData(file, entry, littleEndian, type, count, data)) {
      const double x = tiffReadRealAt(data, type, 0, littleEndian);
      const double y = tiffReadRealAt(data, type, 1, littleEndian);
      if (std::isfinite(x) && std::isfinite(y) && x > 0.0 && y > 0.0 &&
          x + y < 1.0) {
        info.hasAsShotWhiteXY = true;
        info.asShotWhiteXY[0] = static_cast<float>(x);
        info.asShotWhiteXY[1] = static_cast<float>(y);
      }
    } else if (tag == 0xc633 && count >= 1 &&
               tiffEntryData(file, entry, littleEndian, type, count, data)) {
      const double value = tiffReadRealAt(data, type, 0, littleEndian);
      if (std::isfinite(value) && value > 0.0 && value <= 1.0) {
        info.hasShadowScale = true;
        info.shadowScale = static_cast<float>(value);
      }
    } else if (depth == 0 && tag == tcColorimetricReference && type == ttShort &&
               count == 1) {
      info.dngOutputReferred = tiffReadU16(entry + 8, littleEndian) != crSceneReferred;
    } else if (tag == 0x014a &&
               tiffEntryData(file, entry, littleEndian, type, count, data)) {
      const uint32_t childCount =
          std::min<uint32_t>(count, static_cast<uint32_t>(data.size() / std::max(1, tiffTypeSize(type))));
      for (uint32_t i = 0; i < childCount && i < 16; ++i) {
        const int offset = tiffReadValueAt(data, type, i, littleEndian);
        if (offset > 0)
          childIfds.push_back(static_cast<uint32_t>(offset));
      }
    }
  }

  if (matchesLinearRawIfd) {
    static_cast<DngBlackLevelTags &>(info) = std::move(ifdLevels);
    info.hasLinearRawLevels = true;
  }

  unsigned char nextBytes[4];
  const uint32_t nextOffsetPos = ifdOffset + 2u + static_cast<uint32_t>(entryCount) * 12u;
  if (tiffReadAt(file, nextOffsetPos, nextBytes, sizeof(nextBytes))) {
    const uint32_t nextIfd = tiffReadU32(nextBytes, littleEndian);
    if (nextIfd != 0)
      childIfds.push_back(nextIfd);
  }

  for (uint32_t child : childIfds)
    parseDngRawTagIfd(file, littleEndian, child, info, depth + 1, linearRawOffset);
}

static void parseDngRawTagInfo(const char *path, DngRawTagInfo &info, uint64_t linearRawOffset) {
  if (!path)
    return;
  std::ifstream file(path, std::ios::binary);
  if (!file)
    return;

  unsigned char header[8];
  if (!tiffReadAt(file, 0, header, sizeof(header)))
    return;
  const bool littleEndian = header[0] == 'I' && header[1] == 'I';
  const bool bigEndian = header[0] == 'M' && header[1] == 'M';
  if (!littleEndian && !bigEndian)
    return;
  if (tiffReadU16(header + 2, littleEndian) != 42)
    return;

  const uint32_t firstIfd = tiffReadU32(header + 4, littleEndian);
  parseDngRawTagIfd(file, littleEndian, firstIfd, info, 0, linearRawOffset);
}

static bool computeValidDngDefaultCrop(const DngRawTagInfo &rawTags, int bufferLeft,
                                       int bufferTop, int bufferWidth,
                                       int bufferHeight, int outCrop[4]) {
  if (!rawTags.hasDefaultCropOrigin || !rawTags.hasDefaultCropSize) {
    return false;
  }

  const int activeTop = rawTags.hasActiveArea ? rawTags.activeArea[0] : bufferTop;
  const int activeLeft = rawTags.hasActiveArea ? rawTags.activeArea[1] : bufferLeft;
  const int activeBottom = rawTags.hasActiveArea ? rawTags.activeArea[2]
                                                 : bufferTop + bufferHeight;
  const int activeRight = rawTags.hasActiveArea ? rawTags.activeArea[3]
                                                : bufferLeft + bufferWidth;
  const int activeWidth = activeRight - activeLeft;
  const int activeHeight = activeBottom - activeTop;
  const double originH = rawTags.defaultCropOrigin[0];
  const double originV = rawTags.defaultCropOrigin[1];
  const double sizeH = rawTags.defaultCropSize[0];
  const double sizeV = rawTags.defaultCropSize[1];

  if (activeWidth <= 0 || activeHeight <= 0 || !std::isfinite(originH) ||
      !std::isfinite(originV) || !std::isfinite(sizeH) || !std::isfinite(sizeV) ||
      originH < 0.0 || originV < 0.0 || sizeH <= 0.0 || sizeV <= 0.0 ||
      originH + sizeH > static_cast<double>(activeWidth) + 1e-6 ||
      originV + sizeV > static_cast<double>(activeHeight) + 1e-6) {
    return false;
  }

  const int cropLeftRaw = activeLeft + static_cast<int>(std::lround(originH));
  const int cropTopRaw = activeTop + static_cast<int>(std::lround(originV));
  const int cropRightRaw = cropLeftRaw + static_cast<int>(std::lround(sizeH));
  const int cropBottomRaw = cropTopRaw + static_cast<int>(std::lround(sizeV));

  const int cropLeft = cropLeftRaw - bufferLeft;
  const int cropTop = cropTopRaw - bufferTop;
  const int cropRight = cropRightRaw - bufferLeft;
  const int cropBottom = cropBottomRaw - bufferTop;
  if (cropLeft < 0 || cropTop < 0 || cropRight > bufferWidth ||
      cropBottom > bufferHeight || cropRight <= cropLeft ||
      cropBottom <= cropTop) {
    return false;
  }

  outCrop[0] = cropLeft;
  outCrop[1] = cropTop;
  outCrop[2] = cropRight;
  outCrop[3] = cropBottom;
  return true;
}

static int dngCfaColorAt(const DngCfaInfo &info, int row, int col) {
  if (info.repeatRows <= 0 || info.repeatCols <= 0)
    return -1;
  const int r = ((row % info.repeatRows) + info.repeatRows) % info.repeatRows;
  const int c = ((col % info.repeatCols) + info.repeatCols) % info.repeatCols;
  const int idx = r * info.repeatCols + c;
  if (idx < 0 || idx >= info.patternLen)
    return -1;
  const int planeIndex = info.pattern[idx];
  int color = planeIndex;
  if (info.planeColorLen > 0 && planeIndex >= 0 && planeIndex < info.planeColorLen)
    color = info.planeColor[planeIndex];
  return color == 3 ? 1 : color;
}

static bool matchesCfa4x4(const int actual[4][4], const int expected[4][4]) {
  for (int row = 0; row < 4; ++row) {
    for (int col = 0; col < 4; ++col) {
      if (actual[row][col] != expected[row][col])
        return false;
    }
  }
  return true;
}

static int expandedCfaColorForBasePattern(int basePattern, int col, int row,
                                          int blockSize) {
  const int blockCol = (col / blockSize) & 1;
  const int blockRow = (row / blockSize) & 1;
  int channel;
  if (basePattern == 0) { // RGGB
    channel = blockRow == 0 ? (blockCol == 0 ? 0 : 1) : (blockCol == 0 ? 2 : 3);
  } else if (basePattern == 1) { // GRBG
    channel = blockRow == 0 ? (blockCol == 0 ? 1 : 0) : (blockCol == 0 ? 3 : 2);
  } else if (basePattern == 2) { // GBRG
    channel = blockRow == 0 ? (blockCol == 0 ? 2 : 3) : (blockCol == 0 ? 0 : 1);
  } else { // BGGR
    channel = blockRow == 0 ? (blockCol == 0 ? 3 : 2) : (blockCol == 0 ? 1 : 0);
  }
  return channel == 0 ? 0 : (channel == 3 ? 2 : 1);
}

static bool matchesExpandedCfa(const DngCfaInfo &info, int left, int top,
                               int blockSize, int basePattern) {
  const int period = blockSize * 2;
  for (int row = 0; row < period; ++row) {
    for (int col = 0; col < period; ++col) {
      const int actual = dngCfaColorAt(info, top + row, left + col);
      const int expected = expandedCfaColorForBasePattern(basePattern, col, row, blockSize);
      if (actual != expected)
        return false;
    }
  }
  return true;
}

static int identifyQuadCfaFromDng(const DngCfaInfo &info, int left, int top,
                                  int out4x4[4][4]) {
  for (int row = 0; row < 4; ++row) {
    for (int col = 0; col < 4; ++col)
      out4x4[row][col] = dngCfaColorAt(info, top + row, left + col);
  }

  for (int basePattern = 0; basePattern < 4; ++basePattern) {
    if (matchesExpandedCfa(info, left, top, 4, basePattern))
      return 8 + basePattern;
  }

  const int quadRggb[4][4] = {{0, 0, 1, 1},
                              {0, 0, 1, 1},
                              {1, 1, 2, 2},
                              {1, 1, 2, 2}};
  const int quadGrbg[4][4] = {{1, 1, 0, 0},
                              {1, 1, 0, 0},
                              {2, 2, 1, 1},
                              {2, 2, 1, 1}};
  const int quadGbrg[4][4] = {{1, 1, 2, 2},
                              {1, 1, 2, 2},
                              {0, 0, 1, 1},
                              {0, 0, 1, 1}};
  const int quadBggr[4][4] = {{2, 2, 1, 1},
                              {2, 2, 1, 1},
                              {1, 1, 0, 0},
                              {1, 1, 0, 0}};

  if (matchesCfa4x4(out4x4, quadRggb))
    return 4;
  if (matchesCfa4x4(out4x4, quadGrbg))
    return 5;
  if (matchesCfa4x4(out4x4, quadGbrg))
    return 6;
  if (matchesCfa4x4(out4x4, quadBggr))
    return 7;
  return -1;
}

static void exif_callback(void *datap, int tag, int type, int len,
                          unsigned int ord, void *ifp, long long offset) {
  auto *ed = static_cast<ExifData *>(datap);
  auto *stream = static_cast<LibRaw_abstract_datastream *>(ifp);

  int actual_tag = tag & 0xFFFF;
  INT64 current_pos = stream->tell();

  if (offset != 0) {
    stream->seek(offset, SEEK_SET);
  }

  if (actual_tag == 0x8827) { // ISOSpeedRatings
    if (len > 0) {
      if (type == 3)
        ed->iso = sget2(ord, stream);
      else if (type == 4)
        ed->iso = sget4(ord, stream);
    }
  } else if (actual_tag == 0x0112) { // Orientation
    if (len > 0) {
      int orientation = 0;
      if (type == 3)
        orientation = sget2(ord, stream);
      else if (type == 4)
        orientation = sget4(ord, stream);
      
      if (orientation == 3) ed->rotation = 180;
      else if (orientation == 6) ed->rotation = 90;
      else if (orientation == 8) ed->rotation = 270;
      else ed->rotation = 0;
      LOGI("processDngNative: EXIF orientation parsed tag 0x0112 = %d -> rotation = %d", orientation, ed->rotation);
    }
  } else if (actual_tag == 0xC635 || actual_tag == 0xC761) { // NoiseProfile
    if (len > 0) {
      int count = std::min(len, 8);
      for (int i = 0; i < count; i++) {
        if (type == 12) { // DOUBLE
          double val = 0;
          stream->read(&val, 8, 1);
          ed->noiseProfile[i] = (float)val;
        } else if (type == 11) { // FLOAT
          float val = 0;
          stream->read(&val, 4, 1);
          ed->noiseProfile[i] = val;
        }
      }
      if (count > 0)
        ed->hasNoiseProfile = true;
    }
  } else if ((actual_tag == kSonyLensCorrectionTagDistortion ||
              actual_tag == kSonyLensCorrectionTagChromaticAberration ||
              actual_tag == kSonyLensCorrectionTagVignetting) &&
             (tag >> 20) != 0 && type == 8 && len > 0 && len <= 64) {
    // Sony ARW lens correction arrays live in plain TIFF IFDs (SubIFD / SR2SubIFD); the
    // (ifd + 1) << 20 marker excludes Panasonic and CR3 callbacks that reuse low tag numbers.
    std::vector<int16_t> *target =
        actual_tag == kSonyLensCorrectionTagDistortion
            ? &ed->sonyLensCorrection.distortion
            : (actual_tag == kSonyLensCorrectionTagChromaticAberration
                   ? &ed->sonyLensCorrection.chromaticAberration
                   : &ed->sonyLensCorrection.vignetting);
    if (target->empty()) {
      target->resize(len);
      for (int i = 0; i < len; i++) {
        (*target)[i] = static_cast<int16_t>(sget2(ord, stream));
      }
    }
  } else if (actual_tag == 0x9214 ||
             actual_tag == 0xA214) { // SubjectLocation / SubjectArea
    if (len > 0) {
      int count = std::min(len, 4);
      for (int i = 0; i < count; i++) {
        if (type == 3)
          ed->subjectLocation[i] = sget2(ord, stream);
        else if (type == 4)
          ed->subjectLocation[i] = sget4(ord, stream);
      }
      ed->subjectLocationLen = count;
    }
  }

  // Always restore the stream position
  stream->seek(current_pos, SEEK_SET);
}

/**
 * 使用 LibRaw 读取 RAW 文件
 */
JNIEXPORT jobject JNICALL
Java_com_hinnka_mycamera_raw_RawDemosaicProcessor_processDngNative(
    JNIEnv *env, jobject /* this */, jstring filePath, jfloat xr, jfloat yr,
    jfloat xg, jfloat yg, jfloat xb, jfloat yb, jfloat xw, jfloat yw,
    jboolean embeddedCalibrationOnly, jint colorCalibrationMode) {

  const char *path = env->GetStringUTFChars(filePath, nullptr);
  if (path == nullptr) {
    LOGE("Failed to get file path");
    return nullptr;
  }

  LibRaw RawProcessor;
  ExifData ed;
  RawProcessor.set_exifparser_handler(exif_callback, &ed);
  int ret = RawProcessor.open_file(path);
  if (ret != LIBRAW_SUCCESS) {
    LOGE("processDngNative: Failed to open file %s, ret=%d", path, ret);
    env->ReleaseStringUTFChars(filePath, path);
    return nullptr;
  }

  const bool isDngInput = RawProcessor.imgdata.idata.dng_version != 0;
  const auto &unpacker = RawProcessor.get_internal_data_pointer()->unpacker_data;
  // The lossy JPEG decoder already converts its samples to the uint16 linear range.
  const bool hasEncodedLinearRgb = isDngInput && RawProcessor.imgdata.idata.filters == 0 &&
      unpacker.tiff_samples >= 3 && unpacker.tiff_compress != ccLossyJPEG;
  DngRawTagInfo dngRawTagInfo;
  parseDngRawTagInfo(path, dngRawTagInfo, hasEncodedLinearRgb ? unpacker.data_offset : 0);
  if (dngRawTagInfo.hasFixBadPixelsList) {
    RawProcessor.imgdata.rawparams.use_dngsdk = LIBRAW_DNG_ALL;
    RawProcessor.imgdata.rawparams.options |= LIBRAW_RAWOPTIONS_DNG_STAGE2_IFPRESENT;
    LOGI("processDngNative: enabling DNG SDK Stage2 for FixBadPixelsList");
  } else {
    RawProcessor.imgdata.rawparams.use_dngsdk = 0;
  }
  ret = RawProcessor.unpack();
  if (ret != LIBRAW_SUCCESS) {
    LOGE("processDngNative: Failed to unpack %s, ret=%d", path, ret);
    env->ReleaseStringUTFChars(filePath, path);
    return nullptr;
  }
  const bool dngStage2Applied =
      (RawProcessor.imgdata.process_warnings & LIBRAW_WARN_DNG_STAGE2_APPLIED) != 0;

  jobject embeddedPreviewBitmap = nullptr;
  ret = RawProcessor.unpack_thumb();
  if (ret == LIBRAW_SUCCESS) {
    libraw_processed_image_t *thumb = RawProcessor.dcraw_make_mem_thumb(&ret);
    if (thumb && ret == LIBRAW_SUCCESS) {
      if (thumb->type == LIBRAW_IMAGE_JPEG && thumb->data &&
          thumb->data_size > 0) {
        embeddedPreviewBitmap =
            decodeJpegPreviewToBitmap(env, thumb->data, thumb->data_size);
        LOGI("processDngNative: extracted embedded JPEG preview (%d bytes)",
             (int)thumb->data_size);
      } else {
        LOGI("processDngNative: embedded preview ignored because it is not JPEG type=%d",
             thumb->type);
      }
      LibRaw::dcraw_clear_mem(thumb);
    } else {
      LOGI("processDngNative: dcraw_make_mem_thumb failed ret=%d", ret);
    }
  } else {
    LOGI("processDngNative: unpack_thumb failed ret=%d err=%s", ret,
         libraw_strerror(ret));
  }

  const bool hasBayerRaw = RawProcessor.imgdata.rawdata.raw_image != nullptr;
  const bool hasLinearRawColor3 = RawProcessor.imgdata.rawdata.color3_image != nullptr;
  const bool hasLinearRawColor4 =
      RawProcessor.imgdata.rawdata.color4_image != nullptr &&
      RawProcessor.imgdata.idata.filters == 0 &&
      RawProcessor.imgdata.idata.colors >= 3;
  const bool hasLinearRawImage =
      RawProcessor.imgdata.image != nullptr &&
      RawProcessor.imgdata.idata.filters == 0 &&
      RawProcessor.imgdata.idata.colors >= 3;
  if (!hasBayerRaw && !hasLinearRawColor3 && !hasLinearRawColor4 && !hasLinearRawImage) {
    LOGE("processDngNative: raw_image/color3_image/color4_image/image is null after unpack");
    env->ReleaseStringUTFChars(filePath, path);
    return nullptr;
  }

  int left = RawProcessor.imgdata.sizes.left_margin;
  int top = RawProcessor.imgdata.sizes.top_margin;
  int width = RawProcessor.imgdata.sizes.width;
  int height = RawProcessor.imgdata.sizes.height;
  int rawWidth = RawProcessor.imgdata.sizes.raw_width;
  int rawPitch = RawProcessor.imgdata.sizes.raw_pitch;
  const bool useLinearRawRgb =
      !hasBayerRaw && (hasLinearRawColor3 || hasLinearRawColor4 || hasLinearRawImage);
  const jint samplesPerPixel = useLinearRawRgb ? 3 : 1;
  const bool normalizeLinearRgb = useLinearRawRgb && hasEncodedLinearRgb && !dngStage2Applied;

  jint cfaPattern = 0;

  // 判定 CFA 模式。LibRaw COLOR()/FC() folds DNG CFAPattern into the dcraw
  // 2-column filters representation, so Quad Bayer must be detected from the
  // original DNG CFARepeatPatternDim/CFAPattern tags.
  if (useLinearRawRgb) {
    const int color3RowPixels =
        hasLinearRawColor3 && rawPitch > 0
            ? rawPitch / (3 * static_cast<int>(sizeof(unsigned short)))
            : rawWidth;
    LOGI("processDngNative: LinearRaw RGB unpacked "
         "active=%dx%d margin=%d,%d raw=%dx%d rawPitch=%d rowPixels=%d color3=%d color4=%d image=%d",
         width, height, left, top, rawWidth, RawProcessor.imgdata.sizes.raw_height,
         rawPitch, color3RowPixels, hasLinearRawColor3 ? 1 : 0,
         hasLinearRawColor4 ? 1 : 0, hasLinearRawImage ? 1 : 0);
  } else {
    int libRawCfa4x4[4][4];
    for (int row = 0; row < 4; ++row) {
      for (int col = 0; col < 4; ++col) {
        libRawCfa4x4[row][col] = RawProcessor.COLOR(top + row, left + col);
      }
    }
    int dngCfa4x4[4][4] = {{-1, -1, -1, -1},
                           {-1, -1, -1, -1},
                           {-1, -1, -1, -1},
                           {-1, -1, -1, -1}};
    int c00 = libRawCfa4x4[0][0];
    int c01 = libRawCfa4x4[0][1];
    int c10 = libRawCfa4x4[1][0];
    int c11 = libRawCfa4x4[1][1];
    cfaPattern = -1;
    auto normalizedColor = [](int c) { return (c == 3) ? 1 : c; };
    auto isG = [&](int c) { return normalizedColor(c) == 1; };

    DngCfaInfo dngCfaInfo;
    const bool hasDngCfaInfo = parseDngCfaInfo(path, dngCfaInfo);
    if (hasDngCfaInfo) {
      cfaPattern = identifyQuadCfaFromDng(dngCfaInfo, left, top, dngCfa4x4);
      LOGI("processDngNative: DNG CFA tags repeat=%dx%d patternLen=%d "
           "planeColorLen=%d active4x4=[%d,%d,%d,%d/%d,%d,%d,%d/%d,%d,%d,%d/%d,%d,%d,%d] expandedPattern=%d",
           dngCfaInfo.repeatRows, dngCfaInfo.repeatCols, dngCfaInfo.patternLen,
           dngCfaInfo.planeColorLen,
           dngCfa4x4[0][0], dngCfa4x4[0][1], dngCfa4x4[0][2], dngCfa4x4[0][3],
           dngCfa4x4[1][0], dngCfa4x4[1][1], dngCfa4x4[1][2], dngCfa4x4[1][3],
           dngCfa4x4[2][0], dngCfa4x4[2][1], dngCfa4x4[2][2], dngCfa4x4[2][3],
           dngCfa4x4[3][0], dngCfa4x4[3][1], dngCfa4x4[3][2], dngCfa4x4[3][3],
           cfaPattern);
    }

    if (cfaPattern == -1) {
      if (c00 == 0 && isG(c01) && isG(c10) && c11 == 2) {
        cfaPattern = 0; // RGGB
      } else if (isG(c00) && c01 == 0 && c10 == 2 && isG(c11)) {
        cfaPattern = 1; // GRBG
      } else if (isG(c00) && c01 == 2 && c10 == 0 && isG(c11)) {
        cfaPattern = 2; // GBRG
      } else if (c00 == 2 && isG(c01) && isG(c10) && c11 == 0) {
        cfaPattern = 3; // BGGR
      }
    }
    if (cfaPattern == -1) {
      LOGW("processDngNative: Unknown CFA matrix (%d,%d,%d,%d), fallback to RGGB(0) to avoid GPU out-of-bounds crash", c00, c01, c10, c11);
      cfaPattern = 0;
    }
    LOGI("processDngNative: CFA pattern identified from pixel [%d,%d] "
         "libraw2x2=(%d,%d,%d,%d) libraw4x4=[%d,%d,%d,%d/%d,%d,%d,%d/%d,%d,%d,%d/%d,%d,%d,%d] -> %d",
         top, left, c00, c01, c10, c11,
         libRawCfa4x4[0][0], libRawCfa4x4[0][1], libRawCfa4x4[0][2], libRawCfa4x4[0][3],
         libRawCfa4x4[1][0], libRawCfa4x4[1][1], libRawCfa4x4[1][2], libRawCfa4x4[1][3],
         libRawCfa4x4[2][0], libRawCfa4x4[2][1], libRawCfa4x4[2][2], libRawCfa4x4[2][3],
         libRawCfa4x4[3][0], libRawCfa4x4[3][1], libRawCfa4x4[3][2], libRawCfa4x4[3][3],
         cfaPattern);
  }

  const auto &levels = RawProcessor.imgdata.color.dng_levels;
  LOGI("dng black metadata: color.black=%d cblack=%d,%d,%d,%d repeat=%d,%d "
       "dng_black=%d dng_fblack=%f dng_cblack_repeat=%d,%d",
       static_cast<int>(RawProcessor.imgdata.color.black),
       static_cast<int>(RawProcessor.imgdata.color.cblack[0]),
       static_cast<int>(RawProcessor.imgdata.color.cblack[1]),
       static_cast<int>(RawProcessor.imgdata.color.cblack[2]),
       static_cast<int>(RawProcessor.imgdata.color.cblack[3]),
       static_cast<int>(RawProcessor.imgdata.color.cblack[4]),
       static_cast<int>(RawProcessor.imgdata.color.cblack[5]),
       static_cast<int>(levels.dng_black), levels.dng_fblack,
       static_cast<int>(levels.dng_cblack[4]),
       static_cast<int>(levels.dng_cblack[5]));

  const bool blackDeltaApplied =
      useLinearRawRgb || dngStage2Applied ? false
                                         : applyDngBlackLevelDeltas(RawProcessor, dngRawTagInfo);

  // Read the TOTAL effective black level per LibRaw channel.
  // LibRaw stores it as: color.black + cblack[channel] + repeat_pattern[position].
  float librawBlackLevels[4] = {};
  float activeBlackLevels[4] = {};
  float exportedBlackLevels[4] = {};
  if (!useLinearRawRgb && !dngStage2Applied) {
    computeEffectiveBlackLevels(RawProcessor, cfaPattern, left, top, librawBlackLevels);
    mapLibRawBlackLevelsForGpu(RawProcessor, cfaPattern, left, top,
                               librawBlackLevels, activeBlackLevels,
                               exportedBlackLevels);
    // The TIFF tag parser retains rational BlackLevel values while LibRaw's legacy
    // color.black/cblack fields truncate them to integer RAW codes. Export the precise base tag
    // when no deltas exist, or after the deltas have been removed from the pixels above.
    const bool hasBlackLevelDeltas = !dngRawTagInfo.blackDeltaH.empty() ||
                                     !dngRawTagInfo.blackDeltaV.empty();
    if (!hasBlackLevelDeltas || blackDeltaApplied) {
      mapDngTagBlackLevelsForGpu(dngRawTagInfo, cfaPattern,
                                 exportedBlackLevels);
    }
  }
  const double blackPreview0 = !dngRawTagInfo.blackLevel.empty()
                                   ? dngRawTagInfo.blackLevel[0]
                                   : exportedBlackLevels[0];
  const double blackPreview1 = dngRawTagInfo.blackLevel.size() > 1
                                   ? dngRawTagInfo.blackLevel[1]
                                   : exportedBlackLevels[1];
  const double blackPreview2 = dngRawTagInfo.blackLevel.size() > 2
                                   ? dngRawTagInfo.blackLevel[2]
                                   : exportedBlackLevels[2];
  const double blackPreview3 = dngRawTagInfo.blackLevel.size() > 3
                                   ? dngRawTagInfo.blackLevel[3]
                                   : exportedBlackLevels[3];
  LOGI("dng black delta tags: active=%d,%d,%d,%d,%d maskedAreas=%d repeat=%dx%d "
       "blackCount=%zu blackPreview=%f,%f,%f,%f deltaH=%zu[%f,%f] "
       "deltaV=%zu[%f,%f] shadowScale=%f(%d) applied=%d",
       dngRawTagInfo.hasActiveArea ? 1 : 0,
       dngRawTagInfo.hasActiveArea ? dngRawTagInfo.activeArea[0] : top,
       dngRawTagInfo.hasActiveArea ? dngRawTagInfo.activeArea[1] : left,
       dngRawTagInfo.hasActiveArea ? dngRawTagInfo.activeArea[2] : top + height,
       dngRawTagInfo.hasActiveArea ? dngRawTagInfo.activeArea[3] : left + width,
       dngRawTagInfo.maskedAreaCount,
       dngRawTagInfo.blackRepeatRows,
       dngRawTagInfo.blackRepeatCols,
       dngRawTagInfo.blackLevel.size(),
       blackPreview0, blackPreview1, blackPreview2, blackPreview3,
       dngRawTagInfo.blackDeltaH.size(),
       dngRawTagInfo.blackDeltaH.empty() ? 0.0 : dngRawTagInfo.blackDeltaH.front(),
       dngRawTagInfo.blackDeltaH.empty() ? 0.0 : dngRawTagInfo.blackDeltaH.back(),
       dngRawTagInfo.blackDeltaV.size(),
       dngRawTagInfo.blackDeltaV.empty() ? 0.0 : dngRawTagInfo.blackDeltaV.front(),
       dngRawTagInfo.blackDeltaV.empty() ? 0.0 : dngRawTagInfo.blackDeltaV.back(),
       dngRawTagInfo.shadowScale,
       dngRawTagInfo.hasShadowScale ? 1 : 0,
       blackDeltaApplied ? 1 : 0);
  LOGI("dng black levels: librawChannels=%f,%f,%f,%f active2x2=%f,%f,%f,%f "
       "exportedRGGB=%f,%f,%f,%f",
       librawBlackLevels[0], librawBlackLevels[1], librawBlackLevels[2], librawBlackLevels[3],
       activeBlackLevels[0], activeBlackLevels[1], activeBlackLevels[2], activeBlackLevels[3],
       exportedBlackLevels[0], exportedBlackLevels[1], exportedBlackLevels[2], exportedBlackLevels[3]);
  int exportedLscWidth = 0;
  int exportedLscHeight = 0;
  float exportedLscGrid[8] = {
      0.0f, 0.0f, 1.0f, 1.0f,
      0.0f, 0.0f, static_cast<float>(std::max(1, width)), static_cast<float>(std::max(1, height))};
  jfloatArray exportedLscArray = nullptr;
  if (!useLinearRawRgb) {
    exportedLscArray = buildDngLensShadingArray(
        env, RawProcessor, cfaPattern, left, top, !dngStage2Applied,
        exportedLscWidth, exportedLscHeight, exportedLscGrid);
  }
  if (!isDngInput &&
      RawProcessor.imgdata.idata.maker_index == LIBRAW_CAMERAMAKER_Sony) {
    SonyLensCorrection sonyCorrection;
    if (decodeSonyLensCorrection(ed.sonyLensCorrection, sonyCorrection)) {
      std::vector<float> sonyWarp;
      if (buildSonyWarpRectilinear(sonyCorrection, width, height, sonyWarp)) {
        dngRawTagInfo.warpRectilinear.insert(dngRawTagInfo.warpRectilinear.end(),
                                             sonyWarp.begin(), sonyWarp.end());
        dngRawTagInfo.warpRectilinearFlags.push_back(0);
      }
      // Vignetting is a CFA-domain gain like DNG GainMap; LinearRaw/sRAW pixels have no
      // per-site shading stage in the pipeline.
      if (!useLinearRawRgb && exportedLscArray == nullptr) {
        std::vector<float> sonyGainMap;
        if (buildSonyVignettingGainMap(sonyCorrection, width, height, sonyGainMap,
                                       exportedLscWidth, exportedLscHeight,
                                       exportedLscGrid)) {
          exportedLscArray = env->NewFloatArray(static_cast<jsize>(sonyGainMap.size()));
          if (exportedLscArray) {
            env->SetFloatArrayRegion(exportedLscArray, 0,
                                     static_cast<jsize>(sonyGainMap.size()),
                                     sonyGainMap.data());
          }
        }
      }
    } else {
      LOGI("Sony lens correction: no usable embedded parameters "
           "(dist=%zu ca=%zu vig=%zu)",
           ed.sonyLensCorrection.distortion.size(),
           ed.sonyLensCorrection.chromaticAberration.size(),
           ed.sonyLensCorrection.vignetting.size());
    }
  }
  jfloatArray exportedLscGridArray = nullptr;
  if (exportedLscArray) {
    exportedLscGridArray = env->NewFloatArray(8);
    env->SetFloatArrayRegion(exportedLscGridArray, 0, 8, exportedLscGrid);
  }
  LOGI("dng gain map: opcode2_len=%u opcode3_len=%u stage2Applied=%d exported=%d",
       RawProcessor.imgdata.color.dng_levels.rawopcodes[1].len,
       RawProcessor.imgdata.color.dng_levels.rawopcodes[2].len,
       dngStage2Applied ? 1 : 0,
       exportedLscArray ? 1 : 0);

  RawProcessor.imgdata.params.output_bps = 16;
  RawProcessor.imgdata.params.gamm[0] = 1.0; // Linear
  RawProcessor.imgdata.params.gamm[1] = 1.0;
  RawProcessor.imgdata.params.no_auto_bright = 1;
  RawProcessor.imgdata.params.use_camera_wb = 1;
  RawProcessor.imgdata.params.output_color = 0; // Raw color space
  RawProcessor.imgdata.params.user_qual = 14;
  RawProcessor.imgdata.params.fbdd_noiserd = 0;
  RawProcessor.imgdata.params.threshold = 0;
  RawProcessor.imgdata.params.med_passes = 0;

  float selectedWb[4] = {1.0f, 1.0f, 1.0f, 1.0f};
  float cameraWb[4] = {0.0f, 0.0f, 0.0f, 0.0f};
  const bool nikonSraw = useLinearRawRgb &&
      (RawProcessor.imgdata.color.as_shot_wb_applied & LIBRAW_ASWB_NIKON_SRAW) != 0;
  bool hasCameraWb = true;
  for (int i = 0; i < 4; i++) {
    const float val = RawProcessor.imgdata.color.cam_mul[i];
    cameraWb[i] = val;
    if (i < 3 && !(val > 0.0f && std::isfinite(val))) {
      hasCameraWb = false;
    }
    selectedWb[i] = val > 0.0f && std::isfinite(val) ? val : 1.0f;
  }
  // LibRaw leaves cam_mul[3] at zero for ordinary three-color Bayer RAW.
  // Preserve the second green as Gr; checking selectedWb here is too late
  // because its invalid source value was already replaced with 1.0 above.
  if (!(cameraWb[3] > 0.0f && std::isfinite(cameraWb[3]))) {
    selectedWb[3] = selectedWb[1];
  }
  const char *selectedWbSource = hasCameraWb ? "cam_mul" : "unity";
  if (nikonSraw) {
    std::fill_n(selectedWb, 4, 1.0f);
    selectedWbSource = "already applied";
  } else if (!hasCameraWb &&
      computeWbFromDngAsShotWhiteXY(RawProcessor, dngRawTagInfo,
                                    colorCalibrationMode, selectedWb)) {
    selectedWbSource = "AsShotWhiteXY";
  }
  float selectedBase = selectedWb[1] > 0.0f ? selectedWb[1] : 1.0f;
  for (int i = 0; i < 4; i++) {
    selectedWb[i] /= selectedBase;
  }
  LOGI("dng wb metadata: source=%s cam_mul=%f,%f,%f,%f "
       "hasAsShotWhiteXY=%d xy=%f,%f selected=%f,%f,%f,%f",
       selectedWbSource, cameraWb[0], cameraWb[1], cameraWb[2], cameraWb[3],
       dngRawTagInfo.hasAsShotWhiteXY ? 1 : 0, dngRawTagInfo.asShotWhiteXY[0],
       dngRawTagInfo.asShotWhiteXY[1], selectedWb[0], selectedWb[1],
       selectedWb[2], selectedWb[3]);

  // 准备返回结果：仅拷贝有效像素区域，避免把传感器 padding 传回 Kotlin。
  jint rowStride = width * samplesPerPixel * 2;
  size_t outputSize = static_cast<size_t>(rowStride) * height;
  void *outData = malloc(outputSize);
  if (!outData) {
    LOGE("processDngNative: Out of memory");
    env->ReleaseStringUTFChars(filePath, path);
    return nullptr;
  }

  unsigned short *dst = (unsigned short *)outData;
  if (useLinearRawRgb) {
    if (hasLinearRawColor3) {
      unsigned short(*src3)[3] = RawProcessor.imgdata.rawdata.color3_image;
      const int color3RowPixels =
          rawPitch > 0 ? rawPitch / (3 * static_cast<int>(sizeof(unsigned short)))
                       : rawWidth;
      if (color3RowPixels <= 0 || left + width > color3RowPixels) {
        LOGE("processDngNative: invalid LinearRaw RGB pitch: rowPixels=%d left=%d width=%d rawPitch=%d",
             color3RowPixels, left, width, rawPitch);
        free(outData);
        env->ReleaseStringUTFChars(filePath, path);
        return nullptr;
      }
      for (int y = 0; y < height; y++) {
        unsigned short(*srcRow)[3] = src3 + (y + top) * color3RowPixels + left;
        memcpy(dst + static_cast<size_t>(y) * width * 3, srcRow,
               static_cast<size_t>(width) * 3 * sizeof(unsigned short));
      }
    } else if (hasLinearRawColor4) {
      unsigned short(*src4)[4] = RawProcessor.imgdata.rawdata.color4_image;
      const int color4RowPixels =
          rawPitch > 0 ? rawPitch / (4 * static_cast<int>(sizeof(unsigned short)))
                       : rawWidth;
      if (color4RowPixels <= 0 || left + width > color4RowPixels) {
        LOGE("processDngNative: invalid LinearRaw RGB color4 pitch: rowPixels=%d left=%d width=%d rawPitch=%d",
             color4RowPixels, left, width, rawPitch);
        free(outData);
        env->ReleaseStringUTFChars(filePath, path);
        return nullptr;
      }
      for (int y = 0; y < height; y++) {
        unsigned short(*srcRow)[4] = src4 + static_cast<size_t>(y + top) * color4RowPixels + left;
        unsigned short *dstRow = dst + static_cast<size_t>(y) * width * 3;
        for (int x = 0; x < width; x++) {
          dstRow[x * 3 + 0] = srcRow[x][0];
          dstRow[x * 3 + 1] = srcRow[x][1];
          dstRow[x * 3 + 2] = srcRow[x][2];
        }
      }
    } else {
      unsigned short(*src4)[4] = RawProcessor.imgdata.image;
      if (rawWidth <= 0 || left + width > rawWidth) {
        LOGE("processDngNative: invalid LinearRaw image pitch: rawWidth=%d left=%d width=%d",
             rawWidth, left, width);
        free(outData);
        env->ReleaseStringUTFChars(filePath, path);
        return nullptr;
      }
      for (int y = 0; y < height; y++) {
        unsigned short(*srcRow)[4] = src4 + static_cast<size_t>(y + top) * rawWidth + left;
        unsigned short *dstRow = dst + static_cast<size_t>(y) * width * 3;
        for (int x = 0; x < width; x++) {
          dstRow[x * 3 + 0] = srcRow[x][0];
          dstRow[x * 3 + 1] = srcRow[x][1];
          dstRow[x * 3 + 2] = srcRow[x][2];
        }
      }
    }
    if (normalizeLinearRgb) {
      const auto &color = RawProcessor.imgdata.color;
      // LibRaw may convert a floating-point DNG to integers during unpack.
      const double sampleScale = color.fnorm > 0.0f ? color.fnorm : 1.0;
      double defaultWhite = 65535.0;
      if (unpacker.tiff_sampleformat == 3) {
        defaultWhite = 1.0;
      } else if (unpacker.tiff_bps > 0 && unpacker.tiff_bps < 16) {
        defaultWhite = (1u << unpacker.tiff_bps) - 1;
      }
      if (!normalizeDngLinearRgb(dst, width, height, dngRawTagInfo,
                                 unpacker.tiff_samples, sampleScale, defaultWhite)) {
        LOGE("processDngNative: invalid LinearRaw black/white levels");
        free(outData);
        env->ReleaseStringUTFChars(filePath, path);
        return nullptr;
      }
    }
  } else {
    const int rowPixels = rawPitch > 0 ? rawPitch / sizeof(unsigned short) : rawWidth;
    if (width <= 0 || height <= 0 || left + width > rowPixels ||
        top + height > RawProcessor.imgdata.sizes.raw_height) {
      LOGE("processDngNative: invalid Bayer geometry: active=%dx%d margin=%d,%d pitch=%d rawHeight=%d",
           width, height, left, top, rawPitch, RawProcessor.imgdata.sizes.raw_height);
      free(outData);
      env->ReleaseStringUTFChars(filePath, path);
      return nullptr;
    }
    unsigned short *src = RawProcessor.imgdata.rawdata.raw_image;
    for (int y = 0; y < height; y++) {
      memcpy(dst + static_cast<size_t>(y) * width,
             src + static_cast<size_t>(y + top) * rowPixels + left,
             static_cast<size_t>(width) * sizeof(unsigned short));
    }
  }
  jobject rawDataBuffer = env->NewDirectByteBuffer(outData, outputSize);

  // 提取元数据
  jclass dngDataClass = env->FindClass("com/hinnka/mycamera/raw/DngRawData");
  jmethodID constructor =
      env->GetMethodID(dngDataClass, "<init>",
                       "(Ljava/nio/ByteBuffer;IIIIF[F[F[F[F[F[FLjava/lang/String;Ljava/lang/String;IIFF[FII[FFIJF[I[I[F[F[ILandroid/graphics/Bitmap;Lcom/hinnka/mycamera/raw/RawCameraCalibration;ZZ)V");

  jfloatArray blackLevelArray = env->NewFloatArray(4);
  for (int i = 0; i < 4; i++) {
    float val = exportedBlackLevels[i];
    env->SetFloatArrayRegion(blackLevelArray, i, 1, &val);
  }

  jfloatArray preMulArray = env->NewFloatArray(4);
  float preMul[4] = {1.0f, 1.0f, 1.0f, 1.0f};
  if (!nikonSraw) {
    for (int i = 0; i < 4; i++) {
      const float val = RawProcessor.imgdata.color.pre_mul[i];
      preMul[i] = val > 0.0f ? val : 1.0f;
    }
  }
  env->SetFloatArrayRegion(preMulArray, 0, 4, preMul);

  // 白平衡
  jfloatArray wbArray = env->NewFloatArray(4);
  float wb[4] = {1.0f, 1.0f, 1.0f, 1.0f};

  for (int i = 0; i < 4; i++)
    wb[i] = selectedWb[i];
  LOGI("wb: %f, %f, %f, %f", wb[0], wb[1], wb[2], wb[3]); // RGB0 or RGBG
  LOGI("cam_xyz: %f", RawProcessor.imgdata.color.cam_xyz[0][0]);
  LOGI("ccm: %f", RawProcessor.imgdata.color.ccm[0][0]);
  LOGI("cmatrix: %f", RawProcessor.imgdata.color.cmatrix[0][0]);
  LOGI("rgb_cam: %f", RawProcessor.imgdata.color.rgb_cam[0][0]);

  env->SetFloatArrayRegion(wbArray, 0, 1, &wb[0]);
  env->SetFloatArrayRegion(wbArray, 1, 1, &wb[1]);
  if (wb[3] > 0.0f) {
    env->SetFloatArrayRegion(wbArray, 2, 1, &wb[3]);
  } else {
    env->SetFloatArrayRegion(wbArray, 2, 1, &wb[1]);
  }
  env->SetFloatArrayRegion(wbArray, 3, 1, &wb[2]);

  // CCM: DNG color specification semantics. WB is encoded in CameraToPCS.
  Matrix3x3 targetTransform =
      computeXYZD50ToGamut(xr, yr, xg, yg, xb, yb, xw, yw);
  Matrix3x3 colorMatrix1 = Matrix3x3::identity();
  Matrix3x3 colorMatrix2 = Matrix3x3::identity();
  Matrix3x3 forwardMatrix1 = Matrix3x3::identity();
  Matrix3x3 forwardMatrix2 = Matrix3x3::identity();
  Matrix3x3 cameraCalibration1 = Matrix3x3::identity();
  Matrix3x3 cameraCalibration2 = Matrix3x3::identity();

  // Keep the fixed source calibration separate from finalCCM, which is the
  // current frame's WB/working-space transform. Use embedded calibration or the
  // explicit fixed DNG fallback, never LibRaw's model-table cam_xyz.
  Matrix3x3 fixedColorMatrix1 = Matrix3x3::identity();
  Matrix3x3 fixedColorMatrix2 = Matrix3x3::identity();
  Matrix3x3 fixedCameraCalibration1 = Matrix3x3::identity();
  Matrix3x3 fixedCameraCalibration2 = Matrix3x3::identity();
  bool hasFixedColor1 = false;
  bool hasFixedColor2 = false;
  bool hasFixedCalibration1 = false;
  bool hasFixedCalibration2 = false;
  bool hasFixedAnalogBalance = false;
  int fixedIlluminant1 = 0;
  int fixedIlluminant2 = 0;
  std::array<float, 3> fixedAnalogBalance = {1.0f, 1.0f, 1.0f};

  auto readDngColorMatrix = [&](int index, Matrix3x3 &matrix) {
    for (int i = 0; i < 3; i++) {
      for (int j = 0; j < 3; j++) {
        matrix.m[i * 3 + j] =
            RawProcessor.imgdata.color.dng_color[index].colormatrix[i][j];
      }
    }
  };

  auto readDngForwardMatrix = [&](int index, Matrix3x3 &matrix) {
    for (int i = 0; i < 3; i++) {
      for (int j = 0; j < 3; j++) {
        matrix.m[i * 3 + j] =
            RawProcessor.imgdata.color.dng_color[index].forwardmatrix[i][j];
      }
    }
  };

  auto readDngCameraCalibration = [&](int index, Matrix3x3 &matrix) {
    matrix = Matrix3x3::identity();
    bool hasValue = false;
    for (int i = 0; i < 3; ++i) {
      for (int j = 0; j < 3; ++j) {
        const float value =
            RawProcessor.imgdata.color.dng_color[index].calibration[i][j];
        if (std::isfinite(value) && std::abs(value) > 1e-6f) {
          matrix.m[i * 3 + j] = value;
          hasValue = true;
        }
      }
    }
    return isDngInput && hasValue;
  };

  readDngColorMatrix(0, colorMatrix1);
  readDngColorMatrix(1, colorMatrix2);
  readDngForwardMatrix(0, forwardMatrix1);
  readDngForwardMatrix(1, forwardMatrix2);
  bool hasCameraCalibration1 = readDngCameraCalibration(0, cameraCalibration1);
  bool hasCameraCalibration2 = readDngCameraCalibration(1, cameraCalibration2);
  int illuminant1 = RawProcessor.imgdata.color.dng_color[0].illuminant;
  int illuminant2 = RawProcessor.imgdata.color.dng_color[1].illuminant;
  const SourceCalibrationSelection selection = selectSourceCalibration(
      RawProcessor.imgdata.color.dng_color, colorMatrix1, colorMatrix2,
      illuminant1, illuminant2, forwardMatrix1, forwardMatrix2,
      colorCalibrationMode, isDngInput);
  bool hasColor1 = selection.useSource;
  bool hasColor2 = selection.useSource && selection.keepSlot2;
  bool hasForward1 = selection.useForward;
  bool hasForward2 = selection.useForward && selection.keepSlot2 &&
      RawProcessor.imgdata.color.dng_color[1].forwardmatrix_original_type != 0;
  if (selection.useSource && !selection.keepSlot2) {
    illuminant2 = 0;
    hasCameraCalibration2 = false;
  }

  std::array<float, 3> analogBalance = {1.0f, 1.0f, 1.0f};
  for (int i = 0; i < 3; ++i) {
    const float analog = RawProcessor.imgdata.color.dng_levels.analogbalance[i];
    if (analog > 0.0f && std::isfinite(analog)) {
      analogBalance[i] = analog;
    }
  }

  if (selection.useFixed) {
    memcpy(colorMatrix1.m, fixed_raw_calibration::colorMatrix1, sizeof(colorMatrix1.m));
    memcpy(colorMatrix2.m, fixed_raw_calibration::colorMatrix2, sizeof(colorMatrix2.m));
    hasColor1 = hasColor2 = true;
    hasForward1 = hasForward2 = false;
    illuminant1 = fixed_raw_calibration::illuminant1;
    illuminant2 = fixed_raw_calibration::illuminant2;
    memcpy(cameraCalibration1.m, fixed_raw_calibration::cameraCalibration1, sizeof(cameraCalibration1.m));
    memcpy(cameraCalibration2.m, fixed_raw_calibration::cameraCalibration2, sizeof(cameraCalibration2.m));
    hasCameraCalibration1 = hasCameraCalibration2 = true;
    analogBalance = {1.0f, 1.0f, 1.0f};
  }

  if (hasColor1 || hasColor2 || hasForward1 || hasForward2) {
    hasFixedColor1 = hasColor1;
    hasFixedColor2 = hasColor2;
    fixedColorMatrix1 = colorMatrix1;
    fixedColorMatrix2 = colorMatrix2;
    hasFixedCalibration1 = hasCameraCalibration1;
    hasFixedCalibration2 = hasCameraCalibration2;
    fixedCameraCalibration1 = cameraCalibration1;
    fixedCameraCalibration2 = cameraCalibration2;
    fixedIlluminant1 = illuminant1;
    fixedIlluminant2 = illuminant2;
    if (!selection.useFixed && (RawProcessor.imgdata.color.dng_levels.parsedfields &
         LIBRAW_DNGFM_ANALOGBALANCE) != 0) {
      hasFixedAnalogBalance = true;
      fixedAnalogBalance = analogBalance;
    }
  }

  LOGI("dng color metadata: color1=%d color2=%d forward1=%d forward2=%d "
       "ill=%d,%d analog=%f,%f,%f",
       hasColor1 ? 1 : 0, hasColor2 ? 1 : 0, hasForward1 ? 1 : 0,
       hasForward2 ? 1 : 0,
       illuminant1, illuminant2, analogBalance[0],
       analogBalance[1], analogBalance[2]);

  Matrix3x3 camToXYZ = Matrix3x3::identity();
  std::array<float, 2> sdkWhiteXy = {
      std::numeric_limits<float>::quiet_NaN(),
      std::numeric_limits<float>::quiet_NaN(),
  };
  const float cameraGreen =
      std::max((wb[1] + (wb[3] > 0.0f ? wb[3] : wb[1])) * 0.5f, 1e-6f);
  std::array<float, 3> sdkCameraWhite = {
      cameraGreen / std::max(wb[0], 1e-6f),
      1.0f,
      cameraGreen / std::max(wb[2], 1e-6f),
  };
  const float cameraWhiteScale =
      1.0f / std::max(maxVectorEntry(sdkCameraWhite), 1e-6f);
  for (float &value : sdkCameraWhite) {
    value = std::clamp(value * cameraWhiteScale, 0.001f, 1.0f);
  }
  bool hasSdkMatrix = computeDngSdkCameraToPcsD50(
      colorMatrix1, hasColor1, colorMatrix2, hasColor2, forwardMatrix1,
      hasForward1, forwardMatrix2, hasForward2,
      illuminant1, illuminant2, wb,
      cameraCalibration1, cameraCalibration2, analogBalance,
      camToXYZ,
      &sdkWhiteXy, &sdkCameraWhite);
  if (hasSdkMatrix) {
    LOGI("Using DNG color spec path: whiteXY=%f,%f cameraWhite=%f,%f,%f",
         sdkWhiteXy[0], sdkWhiteXy[1], sdkCameraWhite[0],
         sdkCameraWhite[1], sdkCameraWhite[2]);
  } else if (embeddedCalibrationOnly ||
             ((hasForward1 || hasForward2) && dngRawTagInfo.hasAsShotWhiteXY)) {
    // The engine consumes sensor RGB directly when embedded calibration is
    // absent. Do not introduce rgb_cam/cam_xyz and later try to undo them.
    LOGI("RAW_CAMERA_CALIBRATION source=%s prepass=wb-camera-rgb "
         "librawMatrixFallback=disabled",
         hasForward1 || hasForward2 ? "forward-only" : "none");
  } else if (!isDngInput &&
             computeLibRawCameraToXyzD50(RawProcessor, wb, camToXYZ,
                                         &sdkWhiteXy)) {
    hasSdkMatrix = true;
    LOGI("Using LibRaw rgb_cam path for non-DNG RAW: dngVersion=%u",
         RawProcessor.imgdata.idata.dng_version);
  } else {
    Matrix3x3 identity = Matrix3x3::identity();
    std::array<float, 3> unityAnalog = {1.0f, 1.0f, 1.0f};
    auto computeSingleColorFallback = [&](const Matrix3x3 &xyzToCam,
                                          const char *sourceName) {
      std::array<float, 2> fallbackWhiteXy = {0.3457f, 0.3585f};
      if (computeDngSdkCameraToPcsD50(
              xyzToCam, true, identity, false, identity, false, identity,
              false, 21, 0, wb, identity, identity, unityAnalog,
              camToXYZ,
              &fallbackWhiteXy, &sdkCameraWhite)) {
        sdkWhiteXy = fallbackWhiteXy;
        LOGI("Using %s fallback via DNG ColorMatrix path: whiteXY=%f,%f",
             sourceName, fallbackWhiteXy[0], fallbackWhiteXy[1]);
        return true;
      }
      return false;
    };

    float d652d50[9] = {1.0478112f,  0.0228866f, -0.0501270f,
                        0.0295424f,  0.9904844f, -0.0170491f,
                        -0.0092345f, 0.0150436f, 0.7521316f};
    Matrix3x3 adapt;
    memcpy(adapt.m, d652d50, 9 * sizeof(float));

    Matrix3x3 xyzToCam;
    bool hasCamXYZ = false;
    for (int i = 0; i < 3; i++) {
      for (int j = 0; j < 3; j++) {
        // LibRaw cam_xyz[chan][xyz] is already the fixed XYZ -> camera
        // calibration under the matrix convention used by this reader.
        xyzToCam.m[i * 3 + j] = RawProcessor.imgdata.color.cam_xyz[i][j];
        if (std::abs(xyzToCam.m[i * 3 + j]) > 0.0001f)
          hasCamXYZ = true;
      }
    }

    if (hasCamXYZ && computeSingleColorFallback(xyzToCam, "LibRaw cam_xyz")) {
      // camToXYZ set by fallback.
    } else {
      Matrix3x3 camToSRGB;
      bool hasCCM = false;
      for (int i = 0; i < 3; i++) {
        for (int j = 0; j < 3; j++) {
          camToSRGB.m[i * 3 + j] = RawProcessor.imgdata.color.ccm[i][j];
          if (std::abs(camToSRGB.m[i * 3 + j]) > 0.0001f)
            hasCCM = true;
        }
      }

      if (hasCCM) {
        float srgb2xyz[9] = {0.4124564f, 0.3575761f, 0.1804375f,
                             0.2126729f, 0.7151522f, 0.0721750f,
                             0.0193339f, 0.1191920f, 0.9503041f};
        Matrix3x3 mSRGB2XYZ;
        memcpy(mSRGB2XYZ.m, srgb2xyz, 9 * sizeof(float));
        camToXYZ = adapt.multiply(mSRGB2XYZ.multiply(camToSRGB));
        LOGI("Using LibRaw ccm legacy fallback converted to XYZ D50");
      } else {
        Matrix3x3 xyzToCam;
        bool hasCMatrix = false;
        for (int i = 0; i < 3; i++) {
          for (int j = 0; j < 3; j++) {
            xyzToCam.m[i * 3 + j] = RawProcessor.imgdata.color.cmatrix[i][j];
            if (std::abs(xyzToCam.m[i * 3 + j]) > 0.0001f)
              hasCMatrix = true;
          }
        }

        if (!hasCMatrix ||
            !computeSingleColorFallback(xyzToCam, "LibRaw cmatrix")) {
          camToXYZ = Matrix3x3::identity();
          LOGE("No color metadata found at all, using identity");
        }
      }
    }
  }

  Matrix3x3 finalCCM = targetTransform.multiply(camToXYZ);
  if ((embeddedCalibrationOnly ||
       ((hasForward1 || hasForward2) && dngRawTagInfo.hasAsShotWhiteXY)) && !hasSdkMatrix) {
    // The shared linear prepass carries WB camera RGB in this branch; there
    // is no XYZ/ProPhoto conversion. Preserve its usual neutral normalization.
    finalCCM = Matrix3x3::identity();
    for (int i = 0; i < 3; ++i)
      finalCCM.m[i * 3 + i] = 1.0f / sdkCameraWhite[i];
    if (dngRawTagInfo.hasAsShotWhiteXY) {
      sdkWhiteXy = {dngRawTagInfo.asShotWhiteXY[0], dngRawTagInfo.asShotWhiteXY[1]};
    }
  }
  jfloatArray colorMatrixArray = env->NewFloatArray(9);
  env->SetFloatArrayRegion(colorMatrixArray, 0, 9, finalCCM.m);
  jfloatArray cameraWhiteArray = env->NewFloatArray(3);
  env->SetFloatArrayRegion(cameraWhiteArray, 0, 3, sdkCameraWhite.data());
  jfloatArray whitePointXyArray = env->NewFloatArray(2);
  env->SetFloatArrayRegion(whitePointXyArray, 0, 2, sdkWhiteXy.data());
  jstring cameraMake = env->NewStringUTF(RawProcessor.imgdata.idata.make);
  jstring cameraModel = env->NewStringUTF(RawProcessor.imgdata.idata.model);
  jobject rawCameraCalibration = createRawCameraCalibration(
      env, hasFixedColor1, fixedColorMatrix1, hasFixedColor2,
      fixedColorMatrix2, fixedIlluminant1, fixedIlluminant2,
      hasFixedAnalogBalance, fixedAnalogBalance, hasFixedCalibration1,
      fixedCameraCalibration1, hasFixedCalibration2, fixedCameraCalibration2,
      hasForward1, forwardMatrix1, hasForward2, forwardMatrix2);

  LOGI("finalCCM: %f, %f, %f, %f, %f, %f, %f, %f, %f", finalCCM.m[0],
       finalCCM.m[1], finalCCM.m[2], finalCCM.m[3], finalCCM.m[4],
       finalCCM.m[5], finalCCM.m[6], finalCCM.m[7], finalCCM.m[8]);

  // 其它
  jfloat whiteLevel = dngStage2Applied || normalizeLinearRgb
                          ? 65535.0f
                          : (jfloat)RawProcessor.imgdata.color.dng_levels.dng_whitelevel[0];
  if (nikonSraw)
    whiteLevel = static_cast<jfloat>(RawProcessor.imgdata.color.maximum);
  else if (whiteLevel <= 0 && useLinearRawRgb)
    whiteLevel = 65535.0f;
  else if (whiteLevel <= 0)
    whiteLevel = (jfloat)RawProcessor.imgdata.color.maximum;

  jfloat rawBaselineExposure = levels.baseline_exposure;
  const bool hasDngBaselineExposure =
      std::isfinite(rawBaselineExposure) && rawBaselineExposure > -999.0f;
  jfloat baselineExposure = normalizeDngBaselineExposure(levels);
  jfloat shadowScale = dngRawTagInfo.hasShadowScale ? dngRawTagInfo.shadowScale : 1.0f;
  jfloat exposureBias =
      RawProcessor.imgdata.makernotes.common.ExposureCalibrationShift;
  int iso = RawProcessor.imgdata.other.iso_speed;
  if (iso == 0)
    iso = ed.iso;

  jlong shutterSpeedLong =
      (jlong)(RawProcessor.imgdata.other.shutter * 1e9); // ns
  jfloat aperture = RawProcessor.imgdata.other.aperture;

  LOGI("iso = %d, shutterSpeed = %lld aperture = %f baselineExposure = %f "
       "rawBaselineExposure = %f hasBaselineExposure = %d exposureBias = %f",
       iso, (long long)shutterSpeedLong, aperture, baselineExposure,
       rawBaselineExposure, hasDngBaselineExposure ? 1 : 0, exposureBias);

  // ActiveArray: use margins to define the actual active sensor area
  jintArray activeArray = env->NewIntArray(4);
  jint aa[4] = {(jint)RawProcessor.imgdata.sizes.left_margin,
                (jint)RawProcessor.imgdata.sizes.top_margin,
                (jint)RawProcessor.imgdata.sizes.left_margin +
                    (jint)RawProcessor.imgdata.sizes.width,
                (jint)RawProcessor.imgdata.sizes.top_margin +
                    (jint)RawProcessor.imgdata.sizes.height};
  env->SetIntArrayRegion(activeArray, 0, 4, aa);

  // LOGI("aa: %d, %d, %d, %d", aa[0], aa[1], aa[2], aa[3]);

  int defaultCrop[4] = {0, 0, 0, 0};
  bool hasDefaultCrop = computeValidDngDefaultCrop(
      dngRawTagInfo, left, top, width, height, defaultCrop);
  if (!hasDefaultCrop && !isDngInput &&
      RawProcessor.imgdata.idata.maker_index == LIBRAW_CAMERAMAKER_Nikon) {
    const auto &crops = RawProcessor.imgdata.sizes.raw_inset_crops;
    // The second inset, when present, includes the camera's selected aspect ratio.
    for (int index : {1, 0}) {
      const auto &crop = crops[index];
      const int cropLeft = crop.cleft - left;
      const int cropTop = crop.ctop - top;
      const int cropRight = cropLeft + crop.cwidth;
      const int cropBottom = cropTop + crop.cheight;
      if (crop.cwidth > 0 && crop.cheight > 0 && cropLeft >= 0 && cropTop >= 0 &&
          cropRight <= width && cropBottom <= height) {
        defaultCrop[0] = cropLeft;
        defaultCrop[1] = cropTop;
        defaultCrop[2] = cropRight;
        defaultCrop[3] = cropBottom;
        hasDefaultCrop = true;
        break;
      }
    }
  }
  LOGI("RAW_CROP_TRACE stage=NATIVE_DNG_READ activeTag=%d active=%d,%d,%d,%d "
       "originTag=%d origin=%f,%f sizeTag=%d size=%f,%f "
       "valid=%d localCrop=%d,%d,%d,%d buffer=%d,%d,%d,%d",
       dngRawTagInfo.hasActiveArea ? 1 : 0,
       dngRawTagInfo.activeArea[0], dngRawTagInfo.activeArea[1],
       dngRawTagInfo.activeArea[2], dngRawTagInfo.activeArea[3],
       dngRawTagInfo.hasDefaultCropOrigin ? 1 : 0,
       dngRawTagInfo.defaultCropOrigin[0], dngRawTagInfo.defaultCropOrigin[1],
       dngRawTagInfo.hasDefaultCropSize ? 1 : 0,
       dngRawTagInfo.defaultCropSize[0], dngRawTagInfo.defaultCropSize[1],
       hasDefaultCrop ? 1 : 0, defaultCrop[0], defaultCrop[1],
       defaultCrop[2], defaultCrop[3], left, top, width, height);
  jintArray defaultCropArray = nullptr;
  if (hasDefaultCrop) {
    defaultCropArray = env->NewIntArray(4);
    jint dc[4] = {(jint)defaultCrop[0], (jint)defaultCrop[1],
                  (jint)defaultCrop[2], (jint)defaultCrop[3]};
    env->SetIntArrayRegion(defaultCropArray, 0, 4, dc);
  }

  jfloatArray afRegions = nullptr;
  jfloatArray noiseProfileArray = nullptr;
  if (ed.hasNoiseProfile) {
    noiseProfileArray = env->NewFloatArray(8);
    env->SetFloatArrayRegion(noiseProfileArray, 0, 8, ed.noiseProfile);
  }
  jfloatArray warpRectilinearArray = nullptr;
  jintArray warpRectilinearFlagsArray = nullptr;
  if (!dngRawTagInfo.warpRectilinear.empty() &&
      dngRawTagInfo.warpRectilinear.size() % kDngWarpRectilinearRecordFloats == 0 &&
      dngRawTagInfo.warpRectilinearFlags.size() ==
          dngRawTagInfo.warpRectilinear.size() / kDngWarpRectilinearRecordFloats) {
    warpRectilinearArray = env->NewFloatArray(dngRawTagInfo.warpRectilinear.size());
    env->SetFloatArrayRegion(warpRectilinearArray, 0,
                             dngRawTagInfo.warpRectilinear.size(),
                             dngRawTagInfo.warpRectilinear.data());
    warpRectilinearFlagsArray =
        env->NewIntArray(dngRawTagInfo.warpRectilinearFlags.size());
    env->SetIntArrayRegion(warpRectilinearFlagsArray, 0,
                           dngRawTagInfo.warpRectilinearFlags.size(),
                           dngRawTagInfo.warpRectilinearFlags.data());
  }

  jobject dngData = env->NewObject(
      dngDataClass, constructor, rawDataBuffer, width, height, rowStride,
      samplesPerPixel, whiteLevel, blackLevelArray, preMulArray, wbArray,
      colorMatrixArray, cameraWhiteArray, whitePointXyArray, cameraMake,
      cameraModel, cfaPattern, ed.rotation,
      baselineExposure, shadowScale, exportedLscArray, exportedLscWidth,
      exportedLscHeight,
      exportedLscGridArray, exposureBias, iso,
      shutterSpeedLong, aperture, activeArray, defaultCropArray, noiseProfileArray,
      warpRectilinearArray, warpRectilinearFlagsArray,
      embeddedPreviewBitmap, rawCameraCalibration,
      static_cast<jboolean>(dngRawTagInfo.hasAsShotWhiteXY),
      static_cast<jboolean>(isDngInput && dngRawTagInfo.dngOutputReferred));

  // 释放资源
  env->ReleaseStringUTFChars(filePath, path);

  return dngData;
}

/**
 * 释放 DNG RAW 数据的 native 内存
 */
JNIEXPORT void JNICALL Java_com_hinnka_mycamera_raw_DngRawData_freeNativeBuffer(
    JNIEnv *env, jobject /* this */, jobject rawDataBuffer) {
  if (rawDataBuffer == nullptr)
    return;
  void *nativePtr = env->GetDirectBufferAddress(rawDataBuffer);
  if (nativePtr != nullptr) {
    LOGI("Freeing DNG RAW data native buffer: %p", nativePtr);
    free(nativePtr);
  }
}

JNIEXPORT void JNICALL
Java_com_hinnka_mycamera_ml_AiDenoiser_readTileNative(
    JNIEnv *env, jobject, jobject bitmap, jint x, jint y, jint size,
    jfloatArray outArray) {
  if (size <= 0 || env->GetArrayLength(outArray) != size * size * 3) {
    LOGE("AI denoise readTile: invalid tile buffer");
    return;
  }
  AndroidBitmapInfo info;
  void *pixels = nullptr;
  if (AndroidBitmap_getInfo(env, bitmap, &info) < 0 ||
      info.format != ANDROID_BITMAP_FORMAT_RGBA_8888 ||
      AndroidBitmap_lockPixels(env, bitmap, &pixels) < 0) {
    LOGE("AI denoise readTile: failed to lock RGBA_8888 bitmap");
    return;
  }
  auto *out = static_cast<float *>(env->GetPrimitiveArrayCritical(outArray, nullptr));
  if (out != nullptr) {
    const int width = static_cast<int>(info.width);
    const int height = static_cast<int>(info.height);
    const int stride = static_cast<int>(info.stride / 4);
    const auto *src = static_cast<const uint32_t *>(pixels);
    constexpr float kInv255 = 1.0f / 255.0f;
#pragma omp parallel for num_threads(8)
    for (int ty = 0; ty < size; ++ty) {
      const int sy = std::clamp(y + ty, 0, height - 1);
      const uint32_t *row = src + sy * stride;
      float *o = out + ty * size * 3;
      for (int tx = 0; tx < size; ++tx) {
        const uint32_t pixel = row[std::clamp(x + tx, 0, width - 1)];
        o[tx * 3 + 0] = static_cast<float>(pixel & 0xFF) * kInv255;
        o[tx * 3 + 1] = static_cast<float>((pixel >> 8) & 0xFF) * kInv255;
        o[tx * 3 + 2] = static_cast<float>((pixel >> 16) & 0xFF) * kInv255;
      }
    }
    env->ReleasePrimitiveArrayCritical(outArray, out, 0);
  }
  AndroidBitmap_unlockPixels(env, bitmap);
}

JNIEXPORT void JNICALL
Java_com_hinnka_mycamera_ml_AiDenoiser_writeTileNative(
    JNIEnv *env, jobject, jfloatArray tileArray, jobject dstBitmap, jint x,
    jint y, jint size, jint blendLeftEnd, jint blendTopEnd) {
  if (size <= 0 || env->GetArrayLength(tileArray) != size * size * 3) {
    LOGE("AI denoise writeTile: invalid tile buffer");
    return;
  }
  AndroidBitmapInfo info;
  void *pixels = nullptr;
  if (AndroidBitmap_getInfo(env, dstBitmap, &info) < 0 ||
      info.format != ANDROID_BITMAP_FORMAT_RGBA_8888 ||
      AndroidBitmap_lockPixels(env, dstBitmap, &pixels) < 0) {
    LOGE("AI denoise writeTile: failed to lock destination bitmap");
    return;
  }
  const auto *tile = static_cast<const float *>(env->GetPrimitiveArrayCritical(tileArray, nullptr));
  if (tile != nullptr) {
    const int x1 = std::min(x + size, static_cast<int>(info.width));
    const int y1 = std::min(y + size, static_cast<int>(info.height));
    const int stride = static_cast<int>(info.stride / 4);
    auto *dst = static_cast<uint32_t *>(pixels);
    // Weight of this tile over existing content: smoothstep across the band shared with the
    // tile to the left / above, 1 elsewhere.
    auto ramp = [](int p, int start, int end) {
      if (p >= end) return 1.0f;
      const float t = (static_cast<float>(p - start) + 0.5f) / static_cast<float>(end - start);
      return t * t * (3.0f - 2.0f * t);
    };
#pragma omp parallel for num_threads(8)
    for (int py = y; py < y1; ++py) {
      const float wy = ramp(py, y, blendTopEnd);
      const float *trow = tile + (py - y) * size * 3;
      uint32_t *drow = dst + py * stride;
      for (int px = x; px < x1; ++px) {
        const float w = wy * ramp(px, x, blendLeftEnd);
        const float *t = trow + (px - x) * 3;
        const uint32_t d = drow[px];
        uint32_t packed = 0xFF000000u;
        for (int c = 0; c < 3; ++c) {
          float v = std::clamp(t[c], 0.0f, 1.0f) * 255.0f;
          if (w < 1.0f) {
            const float prev = static_cast<float>((d >> (8 * c)) & 0xFF);
            v = prev + (v - prev) * w;
          }
          const auto q = static_cast<uint32_t>(std::clamp(v + 0.5f, 0.0f, 255.0f));
          packed |= q << (8 * c);
        }
        drow[px] = packed;
      }
    }
    env->ReleasePrimitiveArrayCritical(tileArray, const_cast<float *>(tile), JNI_ABORT);
  }
  AndroidBitmap_unlockPixels(env, dstBitmap);
}

JNIEXPORT jobject JNICALL
Java_com_hinnka_mycamera_utils_DirectBufferAllocator_allocateNative(
    JNIEnv *env, jobject, jlong capacity) {
  void* ptr = malloc(capacity);
  if (!ptr) {
    LOGE("Failed to allocate %lld bytes", (long long)capacity);
    return nullptr;
  }
  return env->NewDirectByteBuffer(ptr, capacity);
}

JNIEXPORT jboolean JNICALL
Java_com_hinnka_mycamera_utils_DirectBufferPixelPacker_unpackRgba16TileToRgb16(
    JNIEnv *env, jobject, jobject sourceBuffer, jint sourceWidth,
    jint sourceHeight, jobject destinationBuffer, jint destinationWidth,
    jint destinationHeight, jint destinationLeft, jint destinationTop) {
  if (!sourceBuffer || !destinationBuffer || sourceWidth <= 0 ||
      sourceHeight <= 0 || destinationWidth <= 0 || destinationHeight <= 0 ||
      destinationLeft < 0 || destinationTop < 0 ||
      static_cast<int64_t>(destinationLeft) + sourceWidth > destinationWidth ||
      static_cast<int64_t>(destinationTop) + sourceHeight > destinationHeight) {
    LOGE("unpackRgba16TileToRgb16: invalid geometry src=%dx%d dst=%dx%d at %d,%d",
         sourceWidth, sourceHeight, destinationWidth, destinationHeight,
         destinationLeft, destinationTop);
    return JNI_FALSE;
  }

  auto *source = static_cast<const uint16_t *>(
      env->GetDirectBufferAddress(sourceBuffer));
  auto *destination = static_cast<uint16_t *>(
      env->GetDirectBufferAddress(destinationBuffer));
  const int64_t sourceRequiredBytes =
      static_cast<int64_t>(sourceWidth) * sourceHeight * 4 * sizeof(uint16_t);
  const int64_t destinationRequiredBytes =
      static_cast<int64_t>(destinationWidth) * destinationHeight * 3 *
      sizeof(uint16_t);
  const jlong sourceCapacity = env->GetDirectBufferCapacity(sourceBuffer);
  const jlong destinationCapacity =
      env->GetDirectBufferCapacity(destinationBuffer);
  if (!source || !destination || sourceCapacity < sourceRequiredBytes ||
      destinationCapacity < destinationRequiredBytes) {
    LOGE("unpackRgba16TileToRgb16: invalid buffers src=%p %lld/%lld dst=%p %lld/%lld",
         source, static_cast<long long>(sourceCapacity),
         static_cast<long long>(sourceRequiredBytes), destination,
         static_cast<long long>(destinationCapacity),
         static_cast<long long>(destinationRequiredBytes));
    return JNI_FALSE;
  }

  for (int y = 0; y < sourceHeight; ++y) {
    const uint16_t *sourceRow =
        source + static_cast<size_t>(y) * sourceWidth * 4;
    uint16_t *destinationRow =
        destination +
        (static_cast<size_t>(destinationTop + y) * destinationWidth +
         destinationLeft) *
            3;
    int x = 0;
    for (; x + 8 <= sourceWidth; x += 8) {
      const uint16x8x4_t rgba = vld4q_u16(sourceRow + x * 4);
      uint16x8x3_t rgb;
      rgb.val[0] = rgba.val[0];
      rgb.val[1] = rgba.val[1];
      rgb.val[2] = rgba.val[2];
      vst3q_u16(destinationRow + x * 3, rgb);
    }
    for (; x < sourceWidth; ++x) {
      destinationRow[x * 3] = sourceRow[x * 4];
      destinationRow[x * 3 + 1] = sourceRow[x * 4 + 1];
      destinationRow[x * 3 + 2] = sourceRow[x * 4 + 2];
    }
  }
  return JNI_TRUE;
}

JNIEXPORT jboolean JNICALL
Java_com_hinnka_mycamera_utils_DirectBufferPixelPacker_packRgba16fToRgb16(
    JNIEnv *env, jobject, jobject sourceBuffer, jint width, jint height,
    jobject destinationBuffer) {
  if (!sourceBuffer || !destinationBuffer || width <= 0 || height <= 0) {
    LOGE("packRgba16fToRgb16: invalid geometry %dx%d", width, height);
    return JNI_FALSE;
  }

  const auto *source = static_cast<const uint16_t *>(
      env->GetDirectBufferAddress(sourceBuffer));
  auto *destination = static_cast<uint16_t *>(
      env->GetDirectBufferAddress(destinationBuffer));
  const int64_t pixelCount = static_cast<int64_t>(width) * height;
  const int64_t sourceRequiredBytes =
      pixelCount * 4 * static_cast<int64_t>(sizeof(uint16_t));
  const int64_t destinationRequiredBytes =
      pixelCount * 3 * static_cast<int64_t>(sizeof(uint16_t));
  const jlong sourceCapacity = env->GetDirectBufferCapacity(sourceBuffer);
  const jlong destinationCapacity =
      env->GetDirectBufferCapacity(destinationBuffer);
  if (!source || !destination || sourceCapacity < sourceRequiredBytes ||
      destinationCapacity < destinationRequiredBytes) {
    LOGE("packRgba16fToRgb16: invalid buffers src=%p %lld/%lld dst=%p %lld/%lld",
         source, static_cast<long long>(sourceCapacity),
         static_cast<long long>(sourceRequiredBytes), destination,
         static_cast<long long>(destinationCapacity),
         static_cast<long long>(destinationRequiredBytes));
    return JNI_FALSE;
  }

  for (int64_t pixel = 0; pixel < pixelCount; ++pixel) {
    for (int channel = 0; channel < 3; ++channel) {
      _Float16 half = {};
      const uint16_t bits = source[pixel * 4 + channel];
      static_assert(sizeof(half) == sizeof(bits));
      std::memcpy(&half, &bits, sizeof(bits));
      const float normalized =
          std::clamp(static_cast<float>(half), 0.0f, 1.0f);
      destination[pixel * 3 + channel] = static_cast<uint16_t>(
          std::lround(normalized * 65535.0f));
    }
  }
  return JNI_TRUE;
}

JNIEXPORT jboolean JNICALL
Java_com_hinnka_mycamera_processor_GlesPixelBufferTransfer_uploadRgba16fPboToTexture(
    JNIEnv *, jobject, jint pixelBufferObject, jint textureId, jint width,
    jint height) {
  if (pixelBufferObject <= 0 || textureId <= 0 || width <= 0 || height <= 0) {
    LOGE("uploadRgba16fPboToTexture: invalid pbo=%d texture=%d size=%dx%d",
         pixelBufferObject, textureId, width, height);
    return JNI_FALSE;
  }

  glBindTexture(GL_TEXTURE_2D, static_cast<GLuint>(textureId));
  glBindBuffer(GL_PIXEL_UNPACK_BUFFER, static_cast<GLuint>(pixelBufferObject));
  glPixelStorei(GL_UNPACK_ALIGNMENT, 8);
  glTexSubImage2D(GL_TEXTURE_2D, 0, 0, 0, width, height, GL_RGBA,
                  GL_HALF_FLOAT, nullptr);
  const GLenum error = glGetError();
  glPixelStorei(GL_UNPACK_ALIGNMENT, 1);
  glBindBuffer(GL_PIXEL_UNPACK_BUFFER, 0);
  glBindTexture(GL_TEXTURE_2D, 0);
  if (error != GL_NO_ERROR) {
    LOGE("uploadRgba16fPboToTexture: GL error=0x%x", error);
    return JNI_FALSE;
  }
  return JNI_TRUE;
}

namespace {

class VectorDngStream final : public dng_stream {
public:
  explicit VectorDngStream(std::vector<uint8_t> &buffer,
                           uint32 bufferSize = 64 * 1024)
      : dng_stream(static_cast<dng_abort_sniffer *>(nullptr), bufferSize),
        buffer_(buffer) {}

protected:
  uint64 DoGetLength() override { return static_cast<uint64>(buffer_.size()); }

  void DoRead(void *data, uint32 count, uint64 offset) override {
    if (count == 0 || offset >= buffer_.size()) {
      return;
    }
    const size_t available =
        std::min<size_t>(count, buffer_.size() - static_cast<size_t>(offset));
    std::memcpy(data, buffer_.data() + offset, available);
  }

  void DoSetLength(uint64 length) override {
    buffer_.resize(static_cast<size_t>(length));
  }

  void DoWrite(const void *data, uint32 count, uint64 offset) override {
    if (count == 0) {
      return;
    }
    const size_t end = static_cast<size_t>(offset) + count;
    if (end > buffer_.size()) {
      buffer_.resize(end);
    }
    std::memcpy(buffer_.data() + offset, data, count);
  }

private:
  std::vector<uint8_t> &buffer_;
};

// Matches SuperResolutionDngWriter's 12-bit perceptual LinearizationTable:
// decode[i] = round((0.08 * t + 0.92 * t^2) * 65535), t = i / 4095.
const std::array<uint16_t, 65536> &getLinear16ToNonlinear12Lut() {
  static const std::array<uint16_t, 65536> kEncodeLut = []() {
    std::array<uint16_t, 4096> decode{};
    for (int i = 0; i < 4096; ++i) {
      const double t = static_cast<double>(i) / 4095.0;
      const double mapped = (0.08 * t + 0.92 * t * t) * 65535.0;
      const long long rounded = std::llround(mapped);
      decode[i] = static_cast<uint16_t>(std::clamp<long long>(rounded, 0, 65535));
    }
    decode[0] = 0;
    decode[4095] = 65535;

    std::array<uint16_t, 65536> encode{};
    size_t idx = 0;
    for (int v = 0; v <= 65535; ++v) {
      while (idx + 1 < decode.size() &&
             std::abs(static_cast<int>(decode[idx + 1]) - v) <=
                 std::abs(static_cast<int>(decode[idx]) - v)) {
        ++idx;
      }
      encode[v] = static_cast<uint16_t>(idx);
    }
    return encode;
  }();
  return kEncodeLut;
}

bool pwriteAll(int fd, const uint8_t *data, size_t size, off_t offset) {
  size_t written = 0;
  while (written < size) {
    const ssize_t n =
        ::pwrite(fd, data + written, size - written, offset + static_cast<off_t>(written));
    if (n < 0) {
      if (errno == EINTR) {
        continue;
      }
      LOGE("pwriteAll failed: errno=%d offset=%lld written=%zu/%zu",
           errno, static_cast<long long>(offset), written, size);
      return false;
    }
    if (n == 0) {
      return false;
    }
    written += static_cast<size_t>(n);
  }
  return true;
}

bool encodeLosslessJpegTilesImpl(
    const uint16_t *rawPtr,
    int width,
    int height,
    int samplesPerPixel,
    int bitsPerSample,
    int rowStep,
    int colStep,
    int tileWidth,
    int tileLength,
    bool useNonlinear12BitLut,
    std::vector<std::vector<uint8_t>> &encodedTiles,
    double &encodeWallMs) {
  const int tilesAcross = (width + tileWidth - 1) / tileWidth;
  const int tilesDown = (height + tileLength - 1) / tileLength;
  const int tileCount = tilesAcross * tilesDown;
  if (tileCount <= 0) {
    return false;
  }

  const uint16_t *encodeLut =
      useNonlinear12BitLut ? getLinear16ToNonlinear12Lut().data() : nullptr;

  encodedTiles.clear();
  encodedTiles.resize(static_cast<size_t>(tileCount));

  const unsigned int hwThreads = std::thread::hardware_concurrency();
  const int maxThreads = hwThreads > 0 ? std::min<int>(static_cast<int>(hwThreads), 6) : 4;
  const int workerCount = std::max(1, std::min(tileCount, maxThreads));
  const size_t tileSamples =
      static_cast<size_t>(tileWidth) * static_cast<size_t>(tileLength) *
      static_cast<size_t>(samplesPerPixel);
  const int tileRowStep = tileWidth * samplesPerPixel;

  std::atomic<int> nextTile{0};
  std::atomic<bool> failed{false};

  using Clock = std::chrono::steady_clock;
  const auto startTime = Clock::now();

  auto worker = [&]() {
    std::vector<uint16_t> tileScratch;
    tileScratch.resize(tileSamples);

    while (!failed.load(std::memory_order_relaxed)) {
      const int tileIdx = nextTile.fetch_add(1, std::memory_order_relaxed);
      if (tileIdx >= tileCount) {
        break;
      }

      const int tileCol = tileIdx % tilesAcross;
      const int tileRow = tileIdx / tilesAcross;
      const int x0 = tileCol * tileWidth;
      const int y0 = tileRow * tileLength;
      const int validW = std::min(tileWidth, width - x0);
      const int validH = std::min(tileLength, height - y0);

      try {
        const bool packedFullTile =
            !useNonlinear12BitLut && validW == tileWidth && validH == tileLength;
        const uint16_t *tileSrcPtr = nullptr;
        int srcRowStep = rowStep;
        int srcColStep = colStep;

        if (packedFullTile) {
          tileSrcPtr = rawPtr + static_cast<size_t>(y0) * rowStep +
                       static_cast<size_t>(x0) * colStep;
        } else {
          for (int ty = 0; ty < tileLength; ++ty) {
            const int sy = y0 + std::min(ty, validH - 1);
            const uint16_t *srcRow = rawPtr + static_cast<size_t>(sy) * rowStep;
            uint16_t *dstRow = tileScratch.data() + static_cast<size_t>(ty) * tileRowStep;
            if (colStep == samplesPerPixel && !useNonlinear12BitLut) {
              const size_t validSamples =
                  static_cast<size_t>(validW) * static_cast<size_t>(samplesPerPixel);
              std::memcpy(dstRow,
                          srcRow + static_cast<size_t>(x0) * colStep,
                          validSamples * sizeof(uint16_t));
              if (validW < tileWidth) {
                const uint16_t *edgePixel =
                    dstRow + static_cast<size_t>(validW - 1) * samplesPerPixel;
                for (int tx = validW; tx < tileWidth; ++tx) {
                  uint16_t *dstPixel = dstRow + static_cast<size_t>(tx) * samplesPerPixel;
                  for (int c = 0; c < samplesPerPixel; ++c) {
                    dstPixel[c] = edgePixel[c];
                  }
                }
              }
            } else if (useNonlinear12BitLut) {
              for (int tx = 0; tx < validW; ++tx) {
                const uint16_t *srcPixel =
                    srcRow + static_cast<size_t>(x0 + tx) * colStep;
                uint16_t *dstPixel = dstRow + static_cast<size_t>(tx) * samplesPerPixel;
                for (int c = 0; c < samplesPerPixel; ++c) {
                  dstPixel[c] = encodeLut[srcPixel[c]];
                }
              }
              if (validW < tileWidth) {
                const uint16_t *edgePixel =
                    dstRow + static_cast<size_t>(validW - 1) * samplesPerPixel;
                for (int tx = validW; tx < tileWidth; ++tx) {
                  uint16_t *dstPixel = dstRow + static_cast<size_t>(tx) * samplesPerPixel;
                  for (int c = 0; c < samplesPerPixel; ++c) {
                    dstPixel[c] = edgePixel[c];
                  }
                }
              }
            } else {
              for (int tx = 0; tx < validW; ++tx) {
                const uint16_t *srcPixel =
                    srcRow + static_cast<size_t>(x0 + tx) * colStep;
                uint16_t *dstPixel = dstRow + static_cast<size_t>(tx) * samplesPerPixel;
                for (int c = 0; c < samplesPerPixel; ++c) {
                  dstPixel[c] = srcPixel[c];
                }
              }
              if (validW < tileWidth) {
                const uint16_t *edgePixel =
                    dstRow + static_cast<size_t>(validW - 1) * samplesPerPixel;
                for (int tx = validW; tx < tileWidth; ++tx) {
                  uint16_t *dstPixel = dstRow + static_cast<size_t>(tx) * samplesPerPixel;
                  for (int c = 0; c < samplesPerPixel; ++c) {
                    dstPixel[c] = edgePixel[c];
                  }
                }
              }
            }
          }
          tileSrcPtr = tileScratch.data();
          srcRowStep = tileRowStep;
          srcColStep = samplesPerPixel;
        }

        std::vector<uint8_t> &tileOut = encodedTiles[static_cast<size_t>(tileIdx)];
        tileOut.reserve(tileSamples);
        VectorDngStream stream(tileOut);
        DoEncodeLosslessJPEG(tileSrcPtr,
                             static_cast<uint32>(tileLength),
                             static_cast<uint32>(tileWidth),
                             static_cast<uint32>(samplesPerPixel),
                             static_cast<uint32>(bitsPerSample),
                             static_cast<int32>(srcRowStep),
                             static_cast<int32>(srcColStep),
                             stream);
        stream.Flush();
        if (tileOut.empty()) {
          LOGE("encodeLosslessJpegTilesImpl: empty JPEG stream for tile=%d", tileIdx);
          failed.store(true, std::memory_order_relaxed);
          return;
        }
      } catch (const std::exception &e) {
        LOGE("encodeLosslessJpegTilesImpl: tile=%d exception=%s", tileIdx, e.what());
        failed.store(true, std::memory_order_relaxed);
        return;
      } catch (...) {
        LOGE("encodeLosslessJpegTilesImpl: tile=%d unknown exception", tileIdx);
        failed.store(true, std::memory_order_relaxed);
        return;
      }
    }
  };

  if (workerCount == 1) {
    worker();
  } else {
    std::vector<std::thread> threads;
    threads.reserve(static_cast<size_t>(workerCount - 1));
    for (int t = 0; t < workerCount - 1; ++t) {
      threads.emplace_back(worker);
    }
    worker();
    for (auto &thread : threads) {
      thread.join();
    }
  }

  encodeWallMs =
      std::chrono::duration<double, std::milli>(Clock::now() - startTime).count();
  return !failed.load(std::memory_order_relaxed);
}

bool validateLosslessJpegBuffer(JNIEnv *env, jobject rawBuffer,
                                int width, int height, int samplesPerPixel,
                                int bitsPerSample, int rowStep, int colStep,
                                const uint16_t *&outRawPtr) {
  if (!rawBuffer || width <= 0 || height <= 0 || samplesPerPixel <= 0 ||
      samplesPerPixel > 4 || bitsPerSample <= 0 || bitsPerSample > 16 ||
      rowStep <= 0 || colStep <= 0) {
    LOGE("Lossless JPEG invalid args w=%d h=%d spp=%d bps=%d rowStep=%d colStep=%d",
         width, height, samplesPerPixel, bitsPerSample, rowStep, colStep);
    return false;
  }
  void *rawPtr = env->GetDirectBufferAddress(rawBuffer);
  const jlong capacity = env->GetDirectBufferCapacity(rawBuffer);
  const jlong requiredBytes =
      static_cast<jlong>(height - 1) * rowStep * 2 +
      static_cast<jlong>(width - 1) * colStep * 2 +
      static_cast<jlong>(samplesPerPixel) * 2;
  if (!rawPtr || capacity < requiredBytes) {
    LOGE("Lossless JPEG buffer invalid ptr=%p capacity=%lld required=%lld",
         rawPtr, static_cast<long long>(capacity),
         static_cast<long long>(requiredBytes));
    return false;
  }
  outRawPtr = reinterpret_cast<const uint16_t *>(rawPtr);
  return true;
}

}  // namespace

JNIEXPORT jintArray JNICALL
Java_com_hinnka_mycamera_utils_SuperResolutionDngWriter_encodeLosslessJpegTilesToFdNative(
    JNIEnv *env, jobject, jobject rawBuffer, jint width, jint height,
    jint samplesPerPixel, jint bitsPerSample, jint rowStep, jint colStep,
    jint tileWidth, jint tileLength, jboolean useNonlinear12BitLut,
    jint fd, jlong dataStartOffset) {
  if (tileWidth <= 0 || tileLength <= 0 || fd < 0 || dataStartOffset < 0) {
    LOGE("encodeLosslessJpegTilesToFdNative: invalid tile/fd args tw=%d th=%d fd=%d offset=%lld",
         tileWidth, tileLength, fd, static_cast<long long>(dataStartOffset));
    return nullptr;
  }
  const uint16_t *rawPtr = nullptr;
  if (!validateLosslessJpegBuffer(env, rawBuffer, width, height, samplesPerPixel,
                                  bitsPerSample, rowStep, colStep, rawPtr)) {
    return nullptr;
  }

  using Clock = std::chrono::steady_clock;
  std::vector<std::vector<uint8_t>> encodedTiles;
  double encodeWallMs = 0.0;
  if (!encodeLosslessJpegTilesImpl(
          rawPtr, width, height, samplesPerPixel, bitsPerSample, rowStep, colStep,
          tileWidth, tileLength, useNonlinear12BitLut == JNI_TRUE,
          encodedTiles, encodeWallMs)) {
    return nullptr;
  }

  const auto writeStart = Clock::now();
  const size_t tileCount = encodedTiles.size();
  std::vector<jint> layout(tileCount * 2);
  uint64_t currentOffset = static_cast<uint64_t>(dataStartOffset);
  uint64_t totalCompressedBytes = 0;
  const uint8_t zeroPad = 0;

  for (size_t i = 0; i < tileCount; ++i) {
    const auto &tile = encodedTiles[i];
    if (currentOffset > static_cast<uint64_t>(std::numeric_limits<int32_t>::max()) ||
        tile.size() > static_cast<size_t>(std::numeric_limits<int32_t>::max()) ||
        currentOffset + tile.size() > static_cast<uint64_t>(std::numeric_limits<int32_t>::max())) {
      LOGE("encodeLosslessJpegTilesToFdNative: classic TIFF 32-bit offset overflow");
      return nullptr;
    }
    if (!pwriteAll(fd, tile.data(), tile.size(), static_cast<off_t>(currentOffset))) {
      return nullptr;
    }
    layout[i] = static_cast<jint>(currentOffset);
    layout[tileCount + i] = static_cast<jint>(tile.size());
    currentOffset += tile.size();
    totalCompressedBytes += tile.size();
    if ((currentOffset & 1ULL) != 0ULL && i + 1 < tileCount) {
      if (!pwriteAll(fd, &zeroPad, 1, static_cast<off_t>(currentOffset))) {
        return nullptr;
      }
      currentOffset += 1;
    }
  }
  const double pwriteMs =
      std::chrono::duration<double, std::milli>(Clock::now() - writeStart).count();

  jintArray result = env->NewIntArray(static_cast<jsize>(layout.size()));
  if (!result) {
    LOGE("encodeLosslessJpegTilesToFdNative: failed to allocate layout int array");
    return nullptr;
  }
  env->SetIntArrayRegion(result, 0, static_cast<jsize>(layout.size()), layout.data());
  LOGI("DNG tiled lossless JPEG fd timing size=%dx%d channels=%d bps=%d lut12=%d "
       "tile=%dx%d tiles=%zu bytes=%llu encodeMs=%.2f pwriteMs=%.2f",
       width, height, samplesPerPixel, bitsPerSample,
       useNonlinear12BitLut == JNI_TRUE ? 1 : 0,
       tileWidth, tileLength, tileCount,
       static_cast<unsigned long long>(totalCompressedBytes),
       encodeWallMs, pwriteMs);
  return result;
}

JNIEXPORT jbyteArray JNICALL
Java_com_hinnka_mycamera_utils_SuperResolutionDngWriter_encodeLosslessJpegTilesNative(
    JNIEnv *env, jobject, jobject rawBuffer, jint width, jint height,
    jint samplesPerPixel, jint bitsPerSample, jint rowStep, jint colStep,
    jint tileWidth, jint tileLength, jboolean useNonlinear12BitLut,
    jintArray outTileByteCounts) {
  if (tileWidth <= 0 || tileLength <= 0 || !outTileByteCounts) {
    LOGE("encodeLosslessJpegTilesNative: invalid tile args tw=%d th=%d", tileWidth, tileLength);
    return nullptr;
  }
  const uint16_t *rawPtr = nullptr;
  if (!validateLosslessJpegBuffer(env, rawBuffer, width, height, samplesPerPixel,
                                  bitsPerSample, rowStep, colStep, rawPtr)) {
    return nullptr;
  }

  using Clock = std::chrono::steady_clock;
  std::vector<std::vector<uint8_t>> encodedTiles;
  double encodeWallMs = 0.0;
  if (!encodeLosslessJpegTilesImpl(
          rawPtr, width, height, samplesPerPixel, bitsPerSample, rowStep, colStep,
          tileWidth, tileLength, useNonlinear12BitLut == JNI_TRUE,
          encodedTiles, encodeWallMs)) {
    return nullptr;
  }

  const size_t tileCount = encodedTiles.size();
  if (static_cast<size_t>(env->GetArrayLength(outTileByteCounts)) < tileCount) {
    LOGE("encodeLosslessJpegTilesNative: outTileByteCounts too small");
    return nullptr;
  }

  const auto copyStart = Clock::now();
  uint64_t totalBytes = 0;
  std::vector<jint> counts(tileCount);
  for (size_t i = 0; i < tileCount; ++i) {
    const size_t tileBytes = encodedTiles[i].size();
    counts[i] = static_cast<jint>(tileBytes);
    totalBytes += tileBytes;
    if ((totalBytes & 1ULL) != 0ULL && i + 1 < tileCount) {
      totalBytes += 1;
    }
  }
  if (totalBytes > static_cast<uint64_t>(std::numeric_limits<jsize>::max())) {
    LOGE("encodeLosslessJpegTilesNative: combined stream too large: %llu",
         static_cast<unsigned long long>(totalBytes));
    return nullptr;
  }
  jbyteArray result = env->NewByteArray(static_cast<jsize>(totalBytes));
  if (!result) {
    LOGE("encodeLosslessJpegTilesNative: failed to allocate result byte array");
    return nullptr;
  }
  jsize cursor = 0;
  const jbyte zeroByte = 0;
  for (size_t i = 0; i < tileCount; ++i) {
    const auto &tile = encodedTiles[i];
    const auto tileSize = static_cast<jsize>(tile.size());
    env->SetByteArrayRegion(
        result, cursor, tileSize, reinterpret_cast<const jbyte *>(tile.data()));
    cursor += tileSize;
    if ((cursor & 1) != 0 && i + 1 < tileCount) {
      env->SetByteArrayRegion(result, cursor, 1, &zeroByte);
      cursor += 1;
    }
  }
  env->SetIntArrayRegion(outTileByteCounts, 0, static_cast<jsize>(tileCount), counts.data());
  const double copyMs =
      std::chrono::duration<double, std::milli>(Clock::now() - copyStart).count();
  LOGI("DNG tiled lossless JPEG buffer timing size=%dx%d channels=%d bps=%d lut12=%d "
       "tile=%dx%d tiles=%zu bytes=%llu encodeMs=%.2f jniCopyMs=%.2f",
       width, height, samplesPerPixel, bitsPerSample,
       useNonlinear12BitLut == JNI_TRUE ? 1 : 0,
       tileWidth, tileLength, tileCount,
       static_cast<unsigned long long>(totalBytes),
       encodeWallMs, copyMs);
  return result;
}

JNIEXPORT jbyteArray JNICALL
Java_com_hinnka_mycamera_utils_SuperResolutionDngWriter_encodeLosslessJpegNative(
    JNIEnv *env, jobject, jobject rawBuffer, jint width, jint height,
    jint samplesPerPixel, jint bitsPerSample, jint rowStep, jint colStep) {
  if (!rawBuffer || width <= 0 || height <= 0 || samplesPerPixel <= 0 ||
      samplesPerPixel > 4 || bitsPerSample <= 0 || bitsPerSample > 16 ||
      rowStep <= 0 || colStep <= 0) {
    LOGE("encodeLosslessJpegNative: invalid args w=%d h=%d spp=%d bps=%d rowStep=%d colStep=%d",
         width, height, samplesPerPixel, bitsPerSample, rowStep, colStep);
    return nullptr;
  }

  void *rawPtr = env->GetDirectBufferAddress(rawBuffer);
  jlong capacity = env->GetDirectBufferCapacity(rawBuffer);
  const jlong requiredBytes =
      static_cast<jlong>(height - 1) * rowStep * 2 +
      static_cast<jlong>(width - 1) * colStep * 2 +
      static_cast<jlong>(samplesPerPixel) * 2;
  if (!rawPtr || capacity < requiredBytes) {
    LOGE("encodeLosslessJpegNative: buffer invalid ptr=%p capacity=%lld required=%lld",
         rawPtr, static_cast<long long>(capacity),
         static_cast<long long>(requiredBytes));
    return nullptr;
  }

  try {
    using Clock = std::chrono::steady_clock;
    const auto encodeStart = Clock::now();
    dng_memory_stream stream(gDefaultDNGMemoryAllocator);
    DoEncodeLosslessJPEG(reinterpret_cast<const uint16 *>(rawPtr),
                         static_cast<uint32>(height),
                         static_cast<uint32>(width),
                         static_cast<uint32>(samplesPerPixel),
                         static_cast<uint32>(bitsPerSample),
                         static_cast<int32>(rowStep),
                         static_cast<int32>(colStep),
                         stream);
    const auto flattenStart = Clock::now();
    AutoPtr<dng_memory_block> block(
        stream.AsMemoryBlock(gDefaultDNGMemoryAllocator));
    if (!block.Get() || block->LogicalSize() == 0) {
      LOGE("encodeLosslessJpegNative: DNG SDK returned empty JPEG stream");
      return nullptr;
    }
    if (block->LogicalSize() > static_cast<uint32>(std::numeric_limits<jsize>::max())) {
      LOGE("encodeLosslessJpegNative: JPEG stream too large: %u",
           block->LogicalSize());
      return nullptr;
    }
    const auto jniCopyStart = Clock::now();
    auto size = static_cast<jsize>(block->LogicalSize());
    jbyteArray result = env->NewByteArray(size);
    if (!result) {
      LOGE("encodeLosslessJpegNative: failed to allocate result byte array");
      return nullptr;
    }
    env->SetByteArrayRegion(
        result, 0, size,
        reinterpret_cast<const jbyte *>(block->Buffer()));
    const auto jniCopyEnd = Clock::now();
    LOGI("DNG lossless JPEG timing size=%dx%d channels=%d bytes=%d "
         "encodeMs=%.2f flattenMs=%.2f jniCopyMs=%.2f",
         width, height, samplesPerPixel, size,
         std::chrono::duration<double, std::milli>(flattenStart - encodeStart).count(),
         std::chrono::duration<double, std::milli>(jniCopyStart - flattenStart).count(),
         std::chrono::duration<double, std::milli>(jniCopyEnd - jniCopyStart).count());
    return result;
  } catch (const std::exception &e) {
    LOGE("encodeLosslessJpegNative: exception: %s", e.what());
    return nullptr;
  } catch (...) {
    LOGE("encodeLosslessJpegNative: unknown exception");
    return nullptr;
  }
}

JNIEXPORT jboolean JNICALL
Java_com_hinnka_mycamera_lut_LutConfig_convertUint16LutToHalfFloatNative(
    JNIEnv *env, jclass, jobject srcBuffer, jobject dstBuffer, jint sampleCount) {
  if (!srcBuffer || !dstBuffer || sampleCount <= 0) {
    return JNI_FALSE;
  }
  const auto *src =
      reinterpret_cast<const uint16_t *>(env->GetDirectBufferAddress(srcBuffer));
  auto *dst =
      reinterpret_cast<uint16_t *>(env->GetDirectBufferAddress(dstBuffer));
  const jlong srcCap = env->GetDirectBufferCapacity(srcBuffer);
  const jlong dstCap = env->GetDirectBufferCapacity(dstBuffer);
  const jlong requiredBytes = static_cast<jlong>(sampleCount) * 2;
  if (!src || !dst || srcCap < requiredBytes || dstCap < requiredBytes) {
    return JNI_FALSE;
  }

  constexpr float kInv65535 = 1.0f / 65535.0f;
  int i = 0;
#if defined(__aarch64__)
  const float32x4_t scale = vdupq_n_f32(kInv65535);
  for (; i + 8 <= sampleCount; i += 8) {
    const uint16x8_t u16 = vld1q_u16(src + i);
    const float32x4_t f0 = vmulq_f32(vcvtq_f32_u32(vmovl_u16(vget_low_u16(u16))), scale);
    const float32x4_t f1 = vmulq_f32(vcvtq_f32_u32(vmovl_u16(vget_high_u16(u16))), scale);
    const float16x4_t h0 = vcvt_f16_f32(f0);
    const float16x4_t h1 = vcvt_f16_f32(f1);
    vst1_u16(dst + i, vreinterpret_u16_f16(h0));
    vst1_u16(dst + i + 4, vreinterpret_u16_f16(h1));
  }
#endif
  for (; i < sampleCount; ++i) {
    const __fp16 h = static_cast<__fp16>(static_cast<float>(src[i]) * kInv65535);
    uint16_t bits = 0;
    std::memcpy(&bits, &h, sizeof(bits));
    dst[i] = bits;
  }
  return JNI_TRUE;
}

JNIEXPORT void JNICALL
Java_com_hinnka_mycamera_utils_DirectBufferAllocator_freeNative(
    JNIEnv *env, jobject, jobject buffer) {
  if (!buffer) return;
  void* ptr = env->GetDirectBufferAddress(buffer);
  if (ptr) {
    free(ptr);
  }
}

} // extern "C"
