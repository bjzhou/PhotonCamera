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
  if (tj3Set(encoder.get(), TJPARAM_QUALITY,
             std::clamp(static_cast<int>(quality), 1, 100)) < 0 ||
      tj3Set(encoder.get(), TJPARAM_SUBSAMP, subsampling) < 0 ||
      tj3Set(encoder.get(), TJPARAM_OPTIMIZE, 1) < 0) {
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
    jint quality, jbyteArray icc_profile, jbyteArray exif) {
  try {
    if (output_fd < 0) {
      return 0;
    }
    const auto encode_start = Clock::now();
    const auto jpeg = encodeJpeg(env, bitmap, quality, icc_profile, false);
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
      LOGE("JPEG 4:4:4 failed to write to output");
      return 0;
    }
    LOGD("JPEG 4:4:4 timing baseEncodeMs=%lld writeMs=%lld", encode_ms,
         elapsedMs(write_start));
    return static_cast<jlong>(prefix.size() + jpeg.size - jpeg_offset);
  } catch (const std::exception &error) {
    LOGE("JPEG 4:4:4 export failed: %s", error.what());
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
