#include <algorithm>
#include <android/bitmap.h>
#include <android/log.h>
#include <array>
#include <chrono>
#include <cstring>
#include <exception>
#include <jni.h>
#include <memory>
#include <string>
#include <turbojpeg.h>
#include <vector>

#include "jpeg_r_encoder.h"

#define LOG_TAG "JpegExportNative"
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, LOG_TAG, __VA_ARGS__)
#define LOGD(...) __android_log_print(ANDROID_LOG_DEBUG, LOG_TAG, __VA_ARGS__)

namespace {

using Clock = std::chrono::steady_clock;

long long elapsedMs(Clock::time_point start) {
  return std::chrono::duration_cast<std::chrono::milliseconds>(Clock::now() - start).count();
}

class ScopedBitmapPixels {
public:
  ScopedBitmapPixels(JNIEnv *env, jobject bitmap) : env_(env), bitmap_(bitmap) {
    locked_ = AndroidBitmap_lockPixels(env_, bitmap_, &data_) ==
              ANDROID_BITMAP_RESULT_SUCCESS;
  }

  ~ScopedBitmapPixels() {
    if (locked_) {
      AndroidBitmap_unlockPixels(env_, bitmap_);
    }
  }

  const unsigned char *get() const {
    return locked_ ? static_cast<const unsigned char *>(data_) : nullptr;
  }

private:
  JNIEnv *env_;
  jobject bitmap_;
  void *data_ = nullptr;
  bool locked_ = false;
};

struct TurboJpegDeleter {
  void operator()(unsigned char *data) const { tj3Free(data); }
};

using TurboJpegBuffer = std::unique_ptr<unsigned char, TurboJpegDeleter>;
using TurboJpegEncoder = std::unique_ptr<void, decltype(&tj3Destroy)>;

struct EncodedJpeg {
  TurboJpegBuffer data;
  size_t size = 0;
};

EncodedJpeg encodeJpeg(JNIEnv *env, jobject bitmap, jint quality,
                       jbyteArray icc_profile, bool is_gainmap, bool use444 = true) {
  const char *label = is_gainmap ? "Gain map JPEG" : "Base JPEG";
  AndroidBitmapInfo info{};
  if (!bitmap ||
      AndroidBitmap_getInfo(env, bitmap, &info) != ANDROID_BITMAP_RESULT_SUCCESS ||
      info.width == 0 || info.height == 0 ||
      (info.format != ANDROID_BITMAP_FORMAT_RGBA_8888 &&
       (!is_gainmap || info.format != ANDROID_BITMAP_FORMAT_A_8))) {
    LOGE("%s encode received an unsupported bitmap", label);
    return {};
  }

  const ScopedBitmapPixels pixels(env, bitmap);
  if (!pixels.get()) {
    LOGE("%s encode failed to lock bitmap pixels", label);
    return {};
  }

  TurboJpegEncoder encoder(tj3Init(TJINIT_COMPRESS), tj3Destroy);
  if (!encoder) {
    LOGE("%s encode failed to initialize libjpeg-turbo: %s", label,
         tj3GetErrorStr(nullptr));
    return {};
  }

  const bool grayscale = info.format == ANDROID_BITMAP_FORMAT_A_8;
  const int subsampling = grayscale ? TJSAMP_GRAY : (use444 ? TJSAMP_444 : TJSAMP_420);
  // Single-pass standard Huffman coding produces bit-identical decoded pixels at ~2x encoding speed.
  if (tj3Set(encoder.get(), TJPARAM_QUALITY,
             std::clamp(static_cast<int>(quality), 1, 100)) < 0 ||
      tj3Set(encoder.get(), TJPARAM_SUBSAMP, subsampling) < 0 ||
      tj3Set(encoder.get(), TJPARAM_OPTIMIZE, 0) < 0) {
    LOGE("%s encode failed to configure libjpeg-turbo: %s", label,
         tj3GetErrorStr(encoder.get()));
    return {};
  }

  if (icc_profile) {
    const jsize icc_size = env->GetArrayLength(icc_profile);
    if (icc_size <= 0) {
      LOGE("%s encode received an empty ICC profile", label);
      return {};
    }
    std::vector<unsigned char> icc_bytes(static_cast<size_t>(icc_size));
    env->GetByteArrayRegion(icc_profile, 0, icc_size,
                            reinterpret_cast<jbyte *>(icc_bytes.data()));
    if (env->ExceptionCheck() ||
        tj3SetICCProfile(encoder.get(), icc_bytes.data(), icc_bytes.size()) < 0) {
      LOGE("%s encode failed to attach ICC profile: %s", label,
           tj3GetErrorStr(encoder.get()));
      return {};
    }
  }

  unsigned char *jpeg_buffer = nullptr;
  size_t jpeg_size = 0;
  const int result = tj3Compress8(
      encoder.get(), pixels.get(), static_cast<int>(info.width),
      static_cast<int>(info.stride), static_cast<int>(info.height),
      grayscale ? TJPF_GRAY : TJPF_RGBA, &jpeg_buffer, &jpeg_size);
  EncodedJpeg encoded{TurboJpegBuffer(jpeg_buffer), jpeg_size};
  if (result < 0 || !encoded.data || encoded.size == 0) {
    LOGE("%s encode failed: %s", label, tj3GetErrorStr(encoder.get()));
    return {};
  }
  return encoded;
}

// ExifWriter supplies the APP1 payload. Keeping the marker before packaging
// lets libultrahdr account for it when it writes container offsets.
bool buildExifPrefix(JNIEnv *env, jbyteArray exif, const EncodedJpeg &jpeg,
                     std::vector<unsigned char> *prefix) {
  if (!exif) {
    return true;
  }

  const jsize exif_size = env->GetArrayLength(exif);
  if (exif_size <= 0 || exif_size > 65533 || jpeg.size < 2 ||
      jpeg.data.get()[0] != 0xff || jpeg.data.get()[1] != 0xd8) {
    LOGE("JPEG export received an invalid EXIF payload or JPEG header");
    return false;
  }

  const int marker_length = exif_size + 2;
  *prefix = {0xff, 0xd8, 0xff, 0xe1,
             static_cast<unsigned char>(marker_length >> 8),
             static_cast<unsigned char>(marker_length & 0xff)};
  const size_t payload_offset = prefix->size();
  prefix->resize(payload_offset + static_cast<size_t>(exif_size));
  env->GetByteArrayRegion(exif, 0, exif_size,
                          reinterpret_cast<jbyte *>(prefix->data() + payload_offset));
  return !env->ExceptionCheck();
}

bool copyFloat3(JNIEnv *env, jfloatArray source,
                std::array<float, 3> *destination) {
  if (!source || env->GetArrayLength(source) != 3) {
    return false;
  }
  env->GetFloatArrayRegion(source, 0, 3, destination->data());
  return !env->ExceptionCheck();
}

} // namespace

extern "C" JNIEXPORT jlong JNICALL
Java_com_hinnka_mycamera_gallery_Jpeg444ExportEncoder_writeNative(
    JNIEnv *env, jobject /* this */, jobject bitmap, jint output_fd,
    jint quality, jbyteArray icc_profile, jbyteArray exif,
    jboolean use444_base, jint secondary_output_fd) {
  try {
    if (output_fd < 0) {
      return 0;
    }
    const bool use444 = use444_base == JNI_TRUE;
    const auto encode_start = Clock::now();
    const auto jpeg = encodeJpeg(env, bitmap, quality, icc_profile, false, use444);
    if (!jpeg.data) {
      return 0;
    }
    const auto encode_ms = elapsedMs(encode_start);

    const auto write_start = Clock::now();
    std::vector<unsigned char> prefix;
    if (!buildExifPrefix(env, exif, jpeg, &prefix)) {
      return 0;
    }
    const size_t jpeg_offset = prefix.empty() ? 0 : 2;
    if ((!prefix.empty() && !photon::writeJpegToFd(output_fd, prefix.data(), prefix.size())) ||
        !photon::writeJpegToFd(output_fd, jpeg.data.get() + jpeg_offset,
                                jpeg.size - jpeg_offset)) {
      LOGE("JPEG %s failed to write to output", use444 ? "4:4:4" : "4:2:0");
      return 0;
    }
    const auto primary_write_ms = elapsedMs(write_start);
    long long secondary_write_ms = 0;
    if (secondary_output_fd >= 0) {
      const auto secondary_start = Clock::now();
      const bool secondary_ok =
          (prefix.empty() ||
           photon::writeJpegToFd(secondary_output_fd, prefix.data(), prefix.size())) &&
          photon::writeJpegToFd(secondary_output_fd, jpeg.data.get() + jpeg_offset,
                                jpeg.size - jpeg_offset);
      secondary_write_ms = elapsedMs(secondary_start);
      if (!secondary_ok) {
        LOGE("JPEG %s failed to write secondary preview fd", use444 ? "4:4:4" : "4:2:0");
      }
    }
    const size_t total_bytes = prefix.size() + jpeg.size - jpeg_offset;
    LOGD("JPEG %s timing baseEncodeMs=%lld writeMs=%lld secondaryWriteMs=%lld bytes=%zu",
         use444 ? "4:4:4" : "4:2:0", encode_ms, primary_write_ms, secondary_write_ms,
         total_bytes);
    return static_cast<jlong>(total_bytes);
  } catch (const std::exception &error) {
    LOGE("JPEG export failed: %s", error.what());
    return 0;
  }
}

extern "C" JNIEXPORT jlong JNICALL
Java_com_hinnka_mycamera_gallery_Jpeg444ExportEncoder_writeJpegRNative(
    JNIEnv *env, jobject /* this */, jobject base_bitmap, jobject gainmap_bitmap,
    jint output_fd, jint quality, jint gainmap_quality, jbyteArray icc_profile,
    jbyteArray exif, jint base_color_gamut, jfloatArray ratio_min,
    jfloatArray ratio_max, jfloatArray gamma, jfloatArray epsilon_sdr,
    jfloatArray epsilon_hdr, jfloat display_ratio_sdr,
    jfloat display_ratio_hdr, jboolean use_base_color_space, jboolean use444_base) {
  try {
    photon::JpegRGainmapMetadata metadata;
    if (output_fd < 0 ||
        !copyFloat3(env, ratio_min, &metadata.ratio_min) ||
        !copyFloat3(env, ratio_max, &metadata.ratio_max) ||
        !copyFloat3(env, gamma, &metadata.gamma) ||
        !copyFloat3(env, epsilon_sdr, &metadata.epsilon_sdr) ||
        !copyFloat3(env, epsilon_hdr, &metadata.epsilon_hdr)) {
      LOGE("JPEG_R packaging received an invalid output or gain map metadata");
      return 0;
    }
    metadata.display_ratio_sdr = display_ratio_sdr;
    metadata.display_ratio_hdr = display_ratio_hdr;
    metadata.use_base_color_space = use_base_color_space == JNI_TRUE;

    const auto base_start = Clock::now();
    auto base = encodeJpeg(env, base_bitmap, quality, icc_profile, false, use444_base == JNI_TRUE);
    if (!base.data) {
      return 0;
    }
    const auto base_ms = elapsedMs(base_start);

    const auto gainmap_start = Clock::now();
    const auto gainmap = encodeJpeg(env, gainmap_bitmap, gainmap_quality, nullptr, true);
    if (!gainmap.data) {
      return 0;
    }
    const auto gainmap_ms = elapsedMs(gainmap_start);

    const auto package_start = Clock::now();
    std::vector<unsigned char> prefix;
    if (!buildExifPrefix(env, exif, base, &prefix)) {
      return 0;
    }
    unsigned char *base_data = base.data.get();
    size_t base_size = base.size;
    std::unique_ptr<unsigned char[]> base_with_exif;
    if (!prefix.empty()) {
      base_size = prefix.size() + base.size - 2;
      base_with_exif.reset(new unsigned char[base_size]);
      std::memcpy(base_with_exif.get(), prefix.data(), prefix.size());
      std::memcpy(base_with_exif.get() + prefix.size(), base_data + 2, base.size - 2);
      base_data = base_with_exif.get();
      base.data.reset();
    }

    std::string error;
    const size_t bytes = photon::packageJpegR(
        base_data, base_size, gainmap.data.get(), gainmap.size, output_fd,
        base_color_gamut, metadata, &error);
    if (bytes == 0) {
      LOGE("JPEG_R packaging failed: %s", error.c_str());
      return 0;
    }
    LOGD("JPEG_R timing baseEncodeMs=%lld gainmapEncodeMs=%lld packageAndWriteMs=%lld",
         base_ms, gainmap_ms, elapsedMs(package_start));
    return static_cast<jlong>(bytes);
  } catch (const std::exception &error) {
    LOGE("JPEG_R export failed: %s", error.what());
    return 0;
  }
}

extern "C" JNIEXPORT jboolean JNICALL
Java_com_hinnka_mycamera_gallery_Jpeg444ExportEncoder_isJpegRNative(
    JNIEnv *env, jobject /* this */, jstring path) {
  if (!path) {
    return JNI_FALSE;
  }
  const char *file_path = env->GetStringUTFChars(path, nullptr);
  if (!file_path) {
    return JNI_FALSE;
  }
  bool jpeg_r = false;
  try {
    jpeg_r = photon::isJpegRFile(file_path);
  } catch (const std::exception &error) {
    LOGE("JPEG_R validation failed: %s", error.what());
  }
  env->ReleaseStringUTFChars(path, file_path);
  return jpeg_r ? JNI_TRUE : JNI_FALSE;
}

namespace {

bool compressRgbaToFd(const uint8_t *rgba, int width, int height,
                      int quality, int outputFd, long long *outEncodeMs,
                      size_t *outBytes) {
  const auto encStart = Clock::now();
  TurboJpegEncoder encoder(tj3Init(TJINIT_COMPRESS), tj3Destroy);
  if (!encoder) {
    LOGE("Internal original JPEG failed to init libjpeg-turbo");
    return false;
  }
  if (tj3Set(encoder.get(), TJPARAM_QUALITY, std::clamp(quality, 50, 100)) < 0 ||
      tj3Set(encoder.get(), TJPARAM_SUBSAMP, TJSAMP_420) < 0 ||
      tj3Set(encoder.get(), TJPARAM_OPTIMIZE, 0) < 0) {
    LOGE("Internal original JPEG config failed: %s", tj3GetErrorStr(encoder.get()));
    return false;
  }
  unsigned char *jpegBuf = nullptr;
  size_t jpegSize = 0;
  const int rc = tj3Compress8(
      encoder.get(), rgba, width, width * 4, height, TJPF_RGBA,
      &jpegBuf, &jpegSize);
  TurboJpegBuffer owned(jpegBuf);
  if (rc < 0 || !owned || jpegSize == 0) {
    LOGE("Internal original JPEG encode failed: %s", tj3GetErrorStr(encoder.get()));
    return false;
  }
  const bool ok = photon::writeJpegToFd(outputFd, owned.get(), jpegSize);
  if (outEncodeMs) *outEncodeMs = elapsedMs(encStart);
  if (outBytes) *outBytes = jpegSize;
  return ok;
}

jbyteArray encodeRgbaPixelsToJpegBytes(JNIEnv *env, const uint8_t *src,
                                       int width, int height, int srcStrideBytes,
                                       int inverseRotationDegrees, int quality,
                                       int originalJpegFd, int originalQuality) {
  if (!src || width <= 0 || height <= 0 || srcStrideBytes < width * 4) {
    return nullptr;
  }
  const int rot = ((inverseRotationDegrees % 360) + 360) % 360;
  const int dstW = (rot == 90 || rot == 270) ? height : width;
  const int dstH = (rot == 90 || rot == 270) ? width : height;

  const auto prepStart = Clock::now();
  const size_t totalBytes = static_cast<size_t>(width) * static_cast<size_t>(height) * 4u;
  // Always copy sequentially from src into cached RAM first when writing upright original.jpg
  // or when rot == 0, avoiding slow non-sequential reads on uncached mapped GPU SSBO memory.
  std::vector<uint8_t> upright;
  const uint8_t *rotateSrc = src;
  int rotateSrcStride = srcStrideBytes;
  long long originalMs = 0;
  size_t originalBytes = 0;
  bool originalWritten = false;

  if (rot == 0 || originalJpegFd >= 0) {
    upright.resize(totalBytes);
    for (int y = 0; y < height; ++y) {
      std::memcpy(upright.data() + static_cast<size_t>(y) * width * 4u,
                  src + static_cast<size_t>(y) * srcStrideBytes,
                  static_cast<size_t>(width) * 4u);
    }
    rotateSrc = upright.data();
    rotateSrcStride = width * 4;
    if (originalJpegFd >= 0) {
      originalWritten = compressRgbaToFd(
          upright.data(), width, height, originalQuality, originalJpegFd,
          &originalMs, &originalBytes);
    }
  }

  std::vector<uint8_t> rotatedStorage;
  const uint8_t *previewPixels = nullptr;
  if (rot == 0) {
    previewPixels = upright.data();
  } else {
    rotatedStorage.resize(totalBytes);
    const auto *srcU32 = reinterpret_cast<const uint32_t *>(rotateSrc);
    auto *dstU32 = reinterpret_cast<uint32_t *>(rotatedStorage.data());
    const size_t srcStrideU32 = static_cast<size_t>(rotateSrcStride) / 4u;

    if (rot == 180) {
      for (int y = 0; y < height; ++y) {
        const uint32_t *sRow = srcU32 + static_cast<size_t>(y) * srcStrideU32;
        uint32_t *dRow = dstU32 + static_cast<size_t>(height - 1 - y) * dstW;
        for (int x = 0; x < width; ++x) {
          dRow[width - 1 - x] = sRow[x];
        }
      }
    } else {
      // 32x32 tiled transpose: sequential reads along source rows + cache-resident writes.
      constexpr int kTile = 32;
      for (int ty = 0; ty < height; ty += kTile) {
        const int yEnd = std::min(ty + kTile, height);
        for (int tx = 0; tx < width; tx += kTile) {
          const int xEnd = std::min(tx + kTile, width);
          if (rot == 270) {
            // 90 deg CCW: (x, y) -> (y, width - 1 - x)
            for (int y = ty; y < yEnd; ++y) {
              const uint32_t *sRow = srcU32 + static_cast<size_t>(y) * srcStrideU32;
              for (int x = tx; x < xEnd; ++x) {
                dstU32[static_cast<size_t>(width - 1 - x) * dstW + y] = sRow[x];
              }
            }
          } else {
            // 90 deg CW: (x, y) -> (height - 1 - y, x)
            for (int y = ty; y < yEnd; ++y) {
              const uint32_t *sRow = srcU32 + static_cast<size_t>(y) * srcStrideU32;
              const int dstX = height - 1 - y;
              for (int x = tx; x < xEnd; ++x) {
                dstU32[static_cast<size_t>(x) * dstW + dstX] = sRow[x];
              }
            }
          }
        }
      }
    }
    previewPixels = rotatedStorage.data();
  }
  const auto prepMs = elapsedMs(prepStart) - originalMs;

  const auto encStart = Clock::now();
  TurboJpegEncoder encoder(tj3Init(TJINIT_COMPRESS), tj3Destroy);
  if (!encoder) {
    LOGE("DNG preview encode failed to init libjpeg-turbo");
    return nullptr;
  }
  if (tj3Set(encoder.get(), TJPARAM_QUALITY, std::clamp(quality, 50, 95)) < 0 ||
      tj3Set(encoder.get(), TJPARAM_SUBSAMP, TJSAMP_420) < 0 ||
      tj3Set(encoder.get(), TJPARAM_OPTIMIZE, 0) < 0) {
    LOGE("DNG preview encode config failed: %s", tj3GetErrorStr(encoder.get()));
    return nullptr;
  }

  unsigned char *jpegBuf = nullptr;
  size_t jpegSize = 0;
  const int rc = tj3Compress8(
      encoder.get(), previewPixels, dstW, dstW * 4, dstH, TJPF_RGBA,
      &jpegBuf, &jpegSize);
  TurboJpegBuffer owned(jpegBuf);
  if (rc < 0 || !owned || jpegSize == 0 ||
      jpegSize > static_cast<size_t>(std::numeric_limits<jsize>::max())) {
    LOGE("DNG preview encode failed: %s", tj3GetErrorStr(encoder.get()));
    return nullptr;
  }
  const auto encMs = elapsedMs(encStart);

  jbyteArray out = env->NewByteArray(static_cast<jsize>(jpegSize));
  if (!out) return nullptr;
  env->SetByteArrayRegion(out, 0, static_cast<jsize>(jpegSize),
                          reinterpret_cast<const jbyte *>(owned.get()));
  LOGD("DNG preview JPEG native timing size=%dx%d invRot=%d q=%d bytes=%zu "
       "prepMs=%lld encodeMs=%lld originalWritten=%d originalMs=%lld originalBytes=%zu",
       dstW, dstH, rot, quality, jpegSize, prepMs, encMs,
       originalWritten ? 1 : 0, originalMs, originalBytes);
  return out;
}

} // namespace

extern "C" JNIEXPORT jbyteArray JNICALL
Java_com_hinnka_mycamera_utils_SuperResolutionDngWriter_encodeRgbaBufferToDngPreviewJpegNative(
    JNIEnv *env, jobject /* this */, jobject rgbaBuffer, jint width, jint height,
    jint inverseRotationDegrees, jint quality, jint originalJpegFd, jint originalQuality) {
  if (!rgbaBuffer || width <= 0 || height <= 0) return nullptr;
  const auto *ptr = static_cast<const uint8_t *>(env->GetDirectBufferAddress(rgbaBuffer));
  const jlong cap = env->GetDirectBufferCapacity(rgbaBuffer);
  const jlong required = static_cast<jlong>(width) * static_cast<jlong>(height) * 4L;
  if (!ptr || cap < required) return nullptr;
  try {
    return encodeRgbaPixelsToJpegBytes(env, ptr, width, height, width * 4,
                                       inverseRotationDegrees, quality,
                                       originalJpegFd, originalQuality);
  } catch (const std::exception &e) {
    LOGE("encodeRgbaBufferToDngPreviewJpegNative failed: %s", e.what());
    return nullptr;
  }
}

extern "C" JNIEXPORT jbyteArray JNICALL
Java_com_hinnka_mycamera_utils_SuperResolutionDngWriter_encodeBitmapToDngPreviewJpegNative(
    JNIEnv *env, jobject /* this */, jobject bitmap, jint inverseRotationDegrees,
    jint quality, jint originalJpegFd, jint originalQuality) {
  if (!bitmap) return nullptr;
  AndroidBitmapInfo info{};
  if (AndroidBitmap_getInfo(env, bitmap, &info) != ANDROID_BITMAP_RESULT_SUCCESS ||
      info.format != ANDROID_BITMAP_FORMAT_RGBA_8888 ||
      info.width == 0 || info.height == 0) {
    return nullptr;
  }
  const ScopedBitmapPixels pixels(env, bitmap);
  if (!pixels.get()) return nullptr;
  try {
    return encodeRgbaPixelsToJpegBytes(
        env, pixels.get(), static_cast<int>(info.width), static_cast<int>(info.height),
        static_cast<int>(info.stride), inverseRotationDegrees, quality,
        originalJpegFd, originalQuality);
  } catch (const std::exception &e) {
    LOGE("encodeBitmapToDngPreviewJpegNative failed: %s", e.what());
    return nullptr;
  }
}
