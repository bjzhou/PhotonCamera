#include <algorithm>
#include <array>
#include <chrono>
#include <cmath>
#include <cstddef>
#include <cstdint>
#include <cstring>
#include <jni.h>
#include <vector>

#ifdef _OPENMP
#include <omp.h>
#endif

namespace {

constexpr int kCfaMeterSide = 64;
constexpr int kSpectrumSize = 128;
constexpr double kPi = 3.14159265358979323846;

inline float HalfToFloat(std::uint16_t h) {
  const std::uint32_t sign = static_cast<std::uint32_t>(h & 0x8000u) << 16;
  const std::uint32_t exp = (h >> 10) & 0x1Fu;
  const std::uint32_t mant = h & 0x03FFu;
  std::uint32_t bits = 0;
  if (exp != 0 && exp != 31) {
    bits = sign | ((exp + (127 - 15)) << 23) | (mant << 13);
  } else if (exp == 0) {
    if (mant == 0) {
      bits = sign;
    } else {
      std::uint32_t m = mant;
      std::uint32_t e = 127 - 14;
      while ((m & 0x0400u) == 0) {
        m <<= 1;
        --e;
      }
      m &= 0x03FFu;
      bits = sign | (e << 23) | (m << 13);
    }
  } else {
    bits = sign | 0x7F800000u | (mant << 13);
  }
  float result = 0.0f;
  std::memcpy(&result, &bits, sizeof(result));
  return result;
}

struct SpectrumTables {
  std::array<double, kSpectrumSize> half_bin_cos{};
  std::array<double, kSpectrumSize> half_bin_sin{};
  std::array<double, kSpectrumSize / 2> fft_cos{};
  std::array<double, kSpectrumSize / 2> fft_sin{};
  std::array<int, kSpectrumSize> bit_rev{};

  SpectrumTables() {
    for (int i = 0; i < kSpectrumSize; ++i) {
      const double angle = -kPi * static_cast<double>(i) /
                           static_cast<double>(kSpectrumSize);
      half_bin_cos[i] = std::cos(angle);
      half_bin_sin[i] = std::sin(angle);
    }
    for (int i = 0; i < kSpectrumSize / 2; ++i) {
      const double angle = -2.0 * kPi * static_cast<double>(i) /
                           static_cast<double>(kSpectrumSize);
      fft_cos[i] = std::cos(angle);
      fft_sin[i] = std::sin(angle);
    }
    int reversed = 0;
    bit_rev[0] = 0;
    for (int i = 1; i < kSpectrumSize; ++i) {
      int bit = kSpectrumSize >> 1;
      while ((reversed & bit) != 0) {
        reversed ^= bit;
        bit >>= 1;
      }
      reversed ^= bit;
      bit_rev[i] = reversed;
    }
  }
};

const SpectrumTables& GetSpectrumTables() {
  static const SpectrumTables kTables;
  return kTables;
}

void ForwardFft128(double* real, double* imag, const SpectrumTables& tables) {
  for (int i = 1; i < kSpectrumSize; ++i) {
    const int r = tables.bit_rev[i];
    if (i < r) {
      std::swap(real[i], real[r]);
      std::swap(imag[i], imag[r]);
    }
  }
  for (int length = 2; length <= kSpectrumSize; length <<= 1) {
    const int half = length >> 1;
    const int twiddle_step = kSpectrumSize / length;
    for (int block = 0; block < kSpectrumSize; block += length) {
      for (int offset = 0; offset < half; ++offset) {
        const int twiddle_index = offset * twiddle_step;
        const double tw_r = tables.fft_cos[twiddle_index];
        const double tw_i = tables.fft_sin[twiddle_index];
        const int even_idx = block + offset;
        const int odd_idx = even_idx + half;
        const double odd_r = real[odd_idx] * tw_r - imag[odd_idx] * tw_i;
        const double odd_i = real[odd_idx] * tw_i + imag[odd_idx] * tw_r;
        const double even_r = real[even_idx];
        const double even_i = imag[even_idx];
        real[even_idx] = even_r + odd_r;
        imag[even_idx] = even_i + odd_i;
        real[odd_idx] = even_r - odd_r;
        imag[odd_idx] = even_i - odd_i;
      }
    }
  }
}

void ComputeChannelDirectionalPower(const float* residual,
                                    double* out_power,
                                    const SpectrumTables& tables) {
  std::fill(out_power, out_power + kSpectrumSize, 0.0);
  double real[kSpectrumSize];
  double imag[kSpectrumSize];
  for (int line = 0; line < kSpectrumSize; ++line) {
    const float* row = residual + line * kSpectrumSize;
    for (int pos = 0; pos < kSpectrumSize; ++pos) {
      const double value = static_cast<double>(row[pos]);
      real[pos] = value * tables.half_bin_cos[pos];
      imag[pos] = value * tables.half_bin_sin[pos];
    }
    ForwardFft128(real, imag, tables);
    for (int bin = 0; bin < kSpectrumSize; ++bin) {
      const int fft_idx = (bin + kSpectrumSize / 2) & (kSpectrumSize - 1);
      out_power[bin] +=
          real[fft_idx] * real[fft_idx] + imag[fft_idx] * imag[fft_idx];
    }

    for (int pos = 0; pos < kSpectrumSize; ++pos) {
      const double value =
          static_cast<double>(residual[pos * kSpectrumSize + line]);
      real[pos] = value * tables.half_bin_cos[pos];
      imag[pos] = value * tables.half_bin_sin[pos];
    }
    ForwardFft128(real, imag, tables);
    for (int bin = 0; bin < kSpectrumSize; ++bin) {
      const int fft_idx = (bin + kSpectrumSize / 2) & (kSpectrumSize - 1);
      out_power[bin] +=
          real[fft_idx] * real[fft_idx] + imag[fft_idx] * imag[fft_idx];
    }
  }
}

}  // namespace

extern "C" JNIEXPORT jboolean JNICALL
Java_com_hinnka_mycamera_raw_RawFastMomentsCfaMeter_binRegionSumsNative(
    JNIEnv* env, jobject /* thiz */, jobject raw_buffer, jint byte_offset,
    jint byte_limit, jint row_stride_bytes, jint column_stride_bytes,
    jintArray x_bin_starts_arr, jintArray x_bin_ends_arr,
    jintArray y_bin_starts_arr, jintArray y_bin_ends_arr, jint cfa_origin_x,
    jint cfa_origin_y, jint repeat, jbyteArray color_at_arr,
    jlongArray out_sums_arr, jintArray out_counts_arr) {
  if (raw_buffer == nullptr || x_bin_starts_arr == nullptr ||
      x_bin_ends_arr == nullptr || y_bin_starts_arr == nullptr ||
      y_bin_ends_arr == nullptr || color_at_arr == nullptr ||
      out_sums_arr == nullptr || out_counts_arr == nullptr) {
    return JNI_FALSE;
  }
  if (byte_offset < 0 || byte_limit <= byte_offset || row_stride_bytes <= 0 ||
      column_stride_bytes < static_cast<jint>(sizeof(std::uint16_t)) ||
      (row_stride_bytes & 1) != 0 || (column_stride_bytes & 1) != 0 ||
      repeat < 2 || repeat > 16 || (repeat & (repeat - 1)) != 0) {
    return JNI_FALSE;
  }

  auto* const base = static_cast<const std::uint8_t*>(
      env->GetDirectBufferAddress(raw_buffer));
  const jlong capacity = env->GetDirectBufferCapacity(raw_buffer);
  if (base == nullptr || capacity <= 0 ||
      static_cast<jlong>(byte_limit) > capacity) {
    return JNI_FALSE;
  }
  const std::uint8_t* const source = base + byte_offset;
  if ((reinterpret_cast<std::uintptr_t>(source) &
       (alignof(std::uint16_t) - 1)) != 0) {
    return JNI_FALSE;
  }
  const std::int64_t available_bytes =
      static_cast<std::int64_t>(byte_limit - byte_offset);

  if (env->GetArrayLength(x_bin_starts_arr) != kCfaMeterSide ||
      env->GetArrayLength(x_bin_ends_arr) != kCfaMeterSide ||
      env->GetArrayLength(y_bin_starts_arr) != kCfaMeterSide ||
      env->GetArrayLength(y_bin_ends_arr) != kCfaMeterSide ||
      env->GetArrayLength(color_at_arr) != repeat * repeat ||
      env->GetArrayLength(out_sums_arr) != kCfaMeterSide * kCfaMeterSide * 3 ||
      env->GetArrayLength(out_counts_arr) !=
          kCfaMeterSide * kCfaMeterSide * 3) {
    return JNI_FALSE;
  }

  jint x_starts[kCfaMeterSide];
  jint x_ends[kCfaMeterSide];
  jint y_starts[kCfaMeterSide];
  jint y_ends[kCfaMeterSide];
  jbyte color_at[16 * 16];
  env->GetIntArrayRegion(x_bin_starts_arr, 0, kCfaMeterSide, x_starts);
  env->GetIntArrayRegion(x_bin_ends_arr, 0, kCfaMeterSide, x_ends);
  env->GetIntArrayRegion(y_bin_starts_arr, 0, kCfaMeterSide, y_starts);
  env->GetIntArrayRegion(y_bin_ends_arr, 0, kCfaMeterSide, y_ends);
  env->GetByteArrayRegion(color_at_arr, 0, repeat * repeat, color_at);
  if (env->ExceptionCheck()) {
    env->ExceptionClear();
    return JNI_FALSE;
  }

  for (int i = 0; i < repeat * repeat; ++i) {
    if (color_at[i] < 0 || color_at[i] > 2) {
      return JNI_FALSE;
    }
  }
  int max_x = 0;
  int max_y = 0;
  for (int cell = 0; cell < kCfaMeterSide; ++cell) {
    if (x_starts[cell] < 0 || x_ends[cell] <= x_starts[cell] ||
        y_starts[cell] < 0 || y_ends[cell] <= y_starts[cell]) {
      return JNI_FALSE;
    }
    max_x = std::max(max_x, x_ends[cell] - 1);
    max_y = std::max(max_y, y_ends[cell] - 1);
  }
  const std::int64_t required_bytes =
      static_cast<std::int64_t>(max_y) * row_stride_bytes +
      static_cast<std::int64_t>(max_x) * column_stride_bytes +
      static_cast<std::int64_t>(sizeof(std::uint16_t));
  if (required_bytes > available_bytes) {
    return JNI_FALSE;
  }

  std::vector<jlong> sums(kCfaMeterSide * kCfaMeterSide * 3, 0);
  std::vector<jint> counts(kCfaMeterSide * kCfaMeterSide * 3, 0);
  const int col_stride_samples =
      column_stride_bytes / static_cast<int>(sizeof(std::uint16_t));
  const int phase_mask = repeat - 1;

#pragma omp parallel for schedule(static)
  for (int cell_y = 0; cell_y < kCfaMeterSide; ++cell_y) {
    const int y_start = y_starts[cell_y];
    const int y_end = y_ends[cell_y];
    jlong* const row_sums = sums.data() + cell_y * kCfaMeterSide * 3;
    jint* const row_counts = counts.data() + cell_y * kCfaMeterSide * 3;

    if (repeat == 2 && col_stride_samples == 1) {
      for (int y = y_start; y < y_end; ++y) {
        const auto* const row_ptr = reinterpret_cast<const std::uint16_t*>(
            source + static_cast<std::int64_t>(y) * row_stride_bytes);
        const int phase_row = ((y - cfa_origin_y) & 1) * 2;
        const int even_color = color_at[phase_row + ((0 - cfa_origin_x) & 1)];
        const int odd_color = color_at[phase_row + ((1 - cfa_origin_x) & 1)];

        for (int cell_x = 0; cell_x < kCfaMeterSide; ++cell_x) {
          const int x_start = x_starts[cell_x];
          const int x_end = x_ends[cell_x];
          const int c0 = (x_start & 1) == 0 ? even_color : odd_color;
          const int c1 = (x_start & 1) == 0 ? odd_color : even_color;

          std::uint64_t sum0 = 0;
          std::uint64_t sum1 = 0;
          int x = x_start;
          const int pair_end = x_end - 1;
          for (; x < pair_end; x += 2) {
            sum0 += row_ptr[x];
            sum1 += row_ptr[x + 1];
          }
          const int pairs = (x - x_start) >> 1;
          jlong* const cell_sums = row_sums + cell_x * 3;
          jint* const cell_counts = row_counts + cell_x * 3;
          cell_sums[c0] += static_cast<jlong>(sum0);
          cell_counts[c0] += pairs;
          cell_sums[c1] += static_cast<jlong>(sum1);
          cell_counts[c1] += pairs;
          if (x < x_end) {
            cell_sums[c0] += static_cast<jlong>(row_ptr[x]);
            cell_counts[c0] += 1;
          }
        }
      }
    } else {
      for (int y = y_start; y < y_end; ++y) {
        const auto* const row_ptr = reinterpret_cast<const std::uint16_t*>(
            source + static_cast<std::int64_t>(y) * row_stride_bytes);
        const jbyte* const row_colors =
            color_at + ((y - cfa_origin_y) & phase_mask) * repeat;

        for (int cell_x = 0; cell_x < kCfaMeterSide; ++cell_x) {
          const int x_start = x_starts[cell_x];
          const int x_end = x_ends[cell_x];
          std::uint64_t local_sums[3] = {0, 0, 0};
          int local_counts[3] = {0, 0, 0};
          for (int x = x_start; x < x_end; ++x) {
            const int ch = row_colors[(x - cfa_origin_x) & phase_mask];
            local_sums[ch] += row_ptr[x * col_stride_samples];
            local_counts[ch] += 1;
          }
          jlong* const cell_sums = row_sums + cell_x * 3;
          jint* const cell_counts = row_counts + cell_x * 3;
          for (int ch = 0; ch < 3; ++ch) {
            cell_sums[ch] += static_cast<jlong>(local_sums[ch]);
            cell_counts[ch] += local_counts[ch];
          }
        }
      }
    }
  }

  env->SetLongArrayRegion(out_sums_arr, 0, static_cast<jsize>(sums.size()),
                          sums.data());
  env->SetIntArrayRegion(out_counts_arr, 0, static_cast<jsize>(counts.size()),
                         counts.data());
  if (env->ExceptionCheck()) {
    env->ExceptionClear();
    return JNI_FALSE;
  }
  return JNI_TRUE;
}

extern "C" JNIEXPORT jboolean JNICALL
Java_com_hinnka_mycamera_raw_RawFloatTextureTransfer_copyPackedRedWithOriginHeaderNative(
    JNIEnv* env, jobject /* thiz */, jobject mapped_buffer, jint pixel_count,
    jfloatArray out_header_arr, jfloatArray out_values_arr) {
  if (mapped_buffer == nullptr || pixel_count <= 0 ||
      out_header_arr == nullptr || out_values_arr == nullptr) {
    return JNI_FALSE;
  }
  if (env->GetArrayLength(out_header_arr) < 4 ||
      env->GetArrayLength(out_values_arr) < pixel_count) {
    return JNI_FALSE;
  }
  auto* const src = static_cast<const float*>(
      env->GetDirectBufferAddress(mapped_buffer));
  const jlong capacity = env->GetDirectBufferCapacity(mapped_buffer);
  const std::int64_t required_bytes =
      (static_cast<std::int64_t>(pixel_count) + 4) *
      static_cast<std::int64_t>(sizeof(float));
  if (src == nullptr || capacity < required_bytes) {
    return JNI_FALSE;
  }

  float header[4];
  std::memcpy(header, src + pixel_count, sizeof(header));
  env->SetFloatArrayRegion(out_header_arr, 0, 4, header);
  if (env->ExceptionCheck()) {
    env->ExceptionClear();
    return JNI_FALSE;
  }
  if (header[3] != 1.0f) {
    return JNI_FALSE;
  }
  env->SetFloatArrayRegion(out_values_arr, 0, pixel_count, src);
  if (env->ExceptionCheck()) {
    env->ExceptionClear();
    return JNI_FALSE;
  }
  return JNI_TRUE;
}

extern "C" JNIEXPORT jboolean JNICALL
Java_com_hinnka_mycamera_raw_RawFloatTextureTransfer_extractRgbaRedWithOriginHeaderNative(
    JNIEnv* env, jobject /* thiz */, jobject mapped_buffer, jint pixel_count,
    jfloatArray out_header_arr, jfloatArray out_values_arr) {
  if (mapped_buffer == nullptr || pixel_count <= 0 ||
      out_header_arr == nullptr || out_values_arr == nullptr) {
    return JNI_FALSE;
  }
  if (env->GetArrayLength(out_header_arr) < 4 ||
      env->GetArrayLength(out_values_arr) < pixel_count) {
    return JNI_FALSE;
  }
  auto* const src = static_cast<const float*>(
      env->GetDirectBufferAddress(mapped_buffer));
  const jlong capacity = env->GetDirectBufferCapacity(mapped_buffer);
  const std::int64_t required_bytes =
      static_cast<std::int64_t>(pixel_count) * 4 *
      static_cast<std::int64_t>(sizeof(float));
  if (src == nullptr || capacity < required_bytes) {
    return JNI_FALSE;
  }

  float header[4];
  std::memcpy(header, src, sizeof(header));
  env->SetFloatArrayRegion(out_header_arr, 0, 4, header);
  if (env->ExceptionCheck()) {
    env->ExceptionClear();
    return JNI_FALSE;
  }
  if (header[3] != 1.0f) {
    return JNI_FALSE;
  }

  jboolean copied = JNI_FALSE;
  jfloat* const dst = env->GetFloatArrayElements(out_values_arr, &copied);
  if (dst == nullptr) {
    return JNI_FALSE;
  }
  for (jint i = 0; i < pixel_count; ++i) {
    dst[i] = src[static_cast<std::size_t>(i) * 4];
  }
  env->ReleaseFloatArrayElements(out_values_arr, dst, 0);
  return JNI_TRUE;
}

extern "C" JNIEXPORT jboolean JNICALL
Java_com_hinnka_mycamera_raw_DemosaicNoisePropagationCalibrator_analyzeAtlasNative(
    JNIEnv* env, jobject /* thiz */, jobject rgba_buffer, jint atlas_width,
    jint atlas_height, jint calibration_size, jint analysis_size,
    jint analysis_origin, jint slot_count, jint correlation_slot,
    jfloatArray calculation_wb_arr, jfloatArray rgb_to_yuv_arr,
    jfloatArray out_working_luma_means_arr,
    jdoubleArray out_output_variances_arr, jdoubleArray out_yuv_variances_arr,
    jdoubleArray out_luma_power_arr, jdoubleArray out_chroma_power_arr,
    jlongArray out_timings_ns_arr) {
  if (rgba_buffer == nullptr || calculation_wb_arr == nullptr ||
      rgb_to_yuv_arr == nullptr || out_working_luma_means_arr == nullptr ||
      out_output_variances_arr == nullptr || out_yuv_variances_arr == nullptr ||
      out_luma_power_arr == nullptr || out_chroma_power_arr == nullptr ||
      out_timings_ns_arr == nullptr) {
    return JNI_FALSE;
  }
  if (atlas_width <= 0 || atlas_height <= 0 || calibration_size <= 0 ||
      analysis_size != kSpectrumSize || analysis_origin < 0 ||
      analysis_origin + analysis_size > calibration_size ||
      analysis_origin + analysis_size > atlas_height || slot_count <= 0 ||
      correlation_slot < 0 || correlation_slot >= slot_count ||
      slot_count * calibration_size > atlas_width) {
    return JNI_FALSE;
  }
  if (env->GetArrayLength(calculation_wb_arr) < 3 ||
      env->GetArrayLength(rgb_to_yuv_arr) < 9 ||
      env->GetArrayLength(out_working_luma_means_arr) < slot_count ||
      env->GetArrayLength(out_output_variances_arr) < slot_count * 3 ||
      env->GetArrayLength(out_yuv_variances_arr) < slot_count * 3 ||
      env->GetArrayLength(out_luma_power_arr) < kSpectrumSize ||
      env->GetArrayLength(out_chroma_power_arr) < kSpectrumSize ||
      env->GetArrayLength(out_timings_ns_arr) < 2) {
    return JNI_FALSE;
  }

  auto* const rgba = static_cast<const std::uint16_t*>(
      env->GetDirectBufferAddress(rgba_buffer));
  const jlong capacity = env->GetDirectBufferCapacity(rgba_buffer);
  const std::int64_t required_bytes =
      static_cast<std::int64_t>(atlas_width) * atlas_height * 4 *
      static_cast<std::int64_t>(sizeof(std::uint16_t));
  if (rgba == nullptr || capacity < required_bytes) {
    return JNI_FALSE;
  }

  float wb[3];
  float rgb_to_yuv[9];
  env->GetFloatArrayRegion(calculation_wb_arr, 0, 3, wb);
  env->GetFloatArrayRegion(rgb_to_yuv_arr, 0, 9, rgb_to_yuv);
  if (env->ExceptionCheck()) {
    env->ExceptionClear();
    return JNI_FALSE;
  }

  const int analysis_pixels = analysis_size * analysis_size;
  std::vector<jfloat> working_luma_means(slot_count, 0.0f);
  std::vector<jdouble> output_variances(slot_count * 3, 0.0);
  std::vector<jdouble> yuv_variances(slot_count * 3, 0.0);
  std::vector<float> corr_residuals(3 * analysis_pixels, 0.0f);

  const auto analysis_start = std::chrono::steady_clock::now();
#pragma omp parallel for schedule(static) if (slot_count >= 2)
  for (int slot = 0; slot < slot_count; ++slot) {
    std::vector<float> working_rgb(3 * analysis_pixels);
    float* const rgb_r = working_rgb.data();
    float* const rgb_g = rgb_r + analysis_pixels;
    float* const rgb_b = rgb_g + analysis_pixels;
    double mean0 = 0.0;
    double mean1 = 0.0;
    double mean2 = 0.0;
    const int base_x = slot * calibration_size + analysis_origin;
    int idx = 0;
    for (int y = 0; y < analysis_size; ++y) {
      const int source_y = analysis_origin + y;
      const std::uint16_t* row =
          rgba + (static_cast<std::size_t>(source_y) * atlas_width + base_x) * 4;
      for (int x = 0; x < analysis_size; ++x) {
        const float r = HalfToFloat(row[0]) * wb[0];
        const float g = HalfToFloat(row[1]) * wb[1];
        const float b = HalfToFloat(row[2]) * wb[2];
        rgb_r[idx] = r;
        rgb_g[idx] = g;
        rgb_b[idx] = b;
        mean0 += static_cast<double>(r);
        mean1 += static_cast<double>(g);
        mean2 += static_cast<double>(b);
        row += 4;
        ++idx;
      }
    }
    const double inv_pixels = 1.0 / static_cast<double>(analysis_pixels);
    mean0 *= inv_pixels;
    mean1 *= inv_pixels;
    mean2 *= inv_pixels;
    const double luma_mean =
        static_cast<double>(rgb_to_yuv[0]) * mean0 +
        static_cast<double>(rgb_to_yuv[1]) * mean1 +
        static_cast<double>(rgb_to_yuv[2]) * mean2;
    working_luma_means[slot] = static_cast<jfloat>(luma_mean);

    const float mean0_f = static_cast<float>(mean0);
    const float mean1_f = static_cast<float>(mean1);
    const float mean2_f = static_cast<float>(mean2);
    double out_var0 = 0.0;
    double out_var1 = 0.0;
    double out_var2 = 0.0;
    double yuv_var0 = 0.0;
    double yuv_var1 = 0.0;
    double yuv_var2 = 0.0;
    const bool preserve_residual = (slot == correlation_slot);
    float* const res0 =
        preserve_residual ? corr_residuals.data() : nullptr;
    float* const res1 =
        preserve_residual ? res0 + analysis_pixels : nullptr;
    float* const res2 =
        preserve_residual ? res1 + analysis_pixels : nullptr;

    for (int i = 0; i < analysis_pixels; ++i) {
      const float red = rgb_r[i] - mean0_f;
      const float green = rgb_g[i] - mean1_f;
      const float blue = rgb_b[i] - mean2_f;
      out_var0 += static_cast<double>(red * red);
      out_var1 += static_cast<double>(green * green);
      out_var2 += static_cast<double>(blue * blue);

      const float y_res = rgb_to_yuv[0] * red + rgb_to_yuv[1] * green +
                          rgb_to_yuv[2] * blue;
      const float u_res = rgb_to_yuv[3] * red + rgb_to_yuv[4] * green +
                          rgb_to_yuv[5] * blue;
      const float v_res = rgb_to_yuv[6] * red + rgb_to_yuv[7] * green +
                          rgb_to_yuv[8] * blue;
      yuv_var0 += static_cast<double>(y_res * y_res);
      yuv_var1 += static_cast<double>(u_res * u_res);
      yuv_var2 += static_cast<double>(v_res * v_res);
      if (preserve_residual) {
        res0[i] = y_res;
        res1[i] = u_res;
        res2[i] = v_res;
      }
    }

    output_variances[slot * 3 + 0] = out_var0 * inv_pixels;
    output_variances[slot * 3 + 1] = out_var1 * inv_pixels;
    output_variances[slot * 3 + 2] = out_var2 * inv_pixels;
    yuv_variances[slot * 3 + 0] = yuv_var0 * inv_pixels;
    yuv_variances[slot * 3 + 1] = yuv_var1 * inv_pixels;
    yuv_variances[slot * 3 + 2] = yuv_var2 * inv_pixels;
  }
  const auto analysis_end = std::chrono::steady_clock::now();

  const SpectrumTables& tables = GetSpectrumTables();
  double channel_power[3][kSpectrumSize];
#pragma omp parallel for schedule(static)
  for (int ch = 0; ch < 3; ++ch) {
    ComputeChannelDirectionalPower(
        corr_residuals.data() + ch * analysis_pixels, channel_power[ch],
        tables);
  }
  const double spectrum_norm =
      2.0 * static_cast<double>(kSpectrumSize) * kSpectrumSize;
  jdouble luma_power[kSpectrumSize];
  jdouble chroma_power[kSpectrumSize];
  for (int bin = 0; bin < kSpectrumSize; ++bin) {
    luma_power[bin] = channel_power[0][bin] / spectrum_norm;
    chroma_power[bin] =
        (channel_power[1][bin] + channel_power[2][bin]) / spectrum_norm;
  }
  const auto correlation_end = std::chrono::steady_clock::now();

  const jlong timings_ns[2] = {
      static_cast<jlong>(
          std::chrono::duration_cast<std::chrono::nanoseconds>(
              analysis_end - analysis_start)
              .count()),
      static_cast<jlong>(
          std::chrono::duration_cast<std::chrono::nanoseconds>(
              correlation_end - analysis_end)
              .count()),
  };

  env->SetFloatArrayRegion(out_working_luma_means_arr, 0, slot_count,
                           working_luma_means.data());
  env->SetDoubleArrayRegion(out_output_variances_arr, 0, slot_count * 3,
                            output_variances.data());
  env->SetDoubleArrayRegion(out_yuv_variances_arr, 0, slot_count * 3,
                            yuv_variances.data());
  env->SetDoubleArrayRegion(out_luma_power_arr, 0, kSpectrumSize, luma_power);
  env->SetDoubleArrayRegion(out_chroma_power_arr, 0, kSpectrumSize,
                            chroma_power);
  env->SetLongArrayRegion(out_timings_ns_arr, 0, 2, timings_ns);
  if (env->ExceptionCheck()) {
    env->ExceptionClear();
    return JNI_FALSE;
  }
  return JNI_TRUE;
}

extern "C" JNIEXPORT jboolean JNICALL
Java_com_hinnka_mycamera_raw_DngProfileGainTableValidation_encodeFloat32GainsNative(
    JNIEnv* env, jobject /* thiz */, jfloatArray gains_arr,
    jbyteArray out_bytes_arr, jint byte_offset, jboolean little_endian,
    jfloat min_gain, jfloat max_gain, jfloatArray out_min_max_arr) {
  if (gains_arr == nullptr || out_bytes_arr == nullptr ||
      out_min_max_arr == nullptr || byte_offset < 0 ||
      !std::isfinite(min_gain) || !std::isfinite(max_gain) ||
      max_gain < min_gain) {
    return JNI_FALSE;
  }
  const jsize count = env->GetArrayLength(gains_arr);
  const jsize out_len = env->GetArrayLength(out_bytes_arr);
  if (count <= 0 || env->GetArrayLength(out_min_max_arr) < 2) {
    return JNI_FALSE;
  }
  const std::int64_t required_bytes =
      static_cast<std::int64_t>(byte_offset) +
      static_cast<std::int64_t>(count) *
          static_cast<std::int64_t>(sizeof(float));
  if (required_bytes > static_cast<std::int64_t>(out_len)) {
    return JNI_FALSE;
  }

  jboolean copied = JNI_FALSE;
  jfloat* const gains = env->GetFloatArrayElements(gains_arr, &copied);
  if (gains == nullptr) {
    return JNI_FALSE;
  }

  float observed_min = gains[0];
  float observed_max = gains[0];
  for (jsize i = 1; i < count; ++i) {
    const float v = gains[i];
    if (v < observed_min) observed_min = v;
    if (v > observed_max) observed_max = v;
  }
  const float clamped_min =
      std::min(std::max(observed_min, min_gain), max_gain);
  const float clamped_max =
      std::min(std::max(observed_max, clamped_min), max_gain);

  jboolean out_copied = JNI_FALSE;
  jbyte* const out_bytes = env->GetByteArrayElements(out_bytes_arr, &out_copied);
  if (out_bytes == nullptr) {
    env->ReleaseFloatArrayElements(gains_arr, gains, JNI_ABORT);
    return JNI_FALSE;
  }

  std::uint8_t* const dst =
      reinterpret_cast<std::uint8_t*>(out_bytes) + byte_offset;
  constexpr std::uint16_t kEndianProbe = 0x0102u;
  const bool host_is_little_endian =
      (*reinterpret_cast<const std::uint8_t*>(&kEndianProbe) == 0x02u);
  if ((little_endian == JNI_TRUE) == host_is_little_endian) {
    std::memcpy(dst, gains, static_cast<std::size_t>(count) * sizeof(float));
  } else {
    const auto* const src_words = reinterpret_cast<const std::uint32_t*>(gains);
    for (jsize i = 0; i < count; ++i) {
      const std::uint32_t swapped = __builtin_bswap32(src_words[i]);
      std::memcpy(dst + static_cast<std::size_t>(i) * 4, &swapped, 4);
    }
  }

  env->ReleaseByteArrayElements(out_bytes_arr, out_bytes, 0);
  env->ReleaseFloatArrayElements(gains_arr, gains, JNI_ABORT);

  const jfloat min_max[2] = {clamped_min, clamped_max};
  env->SetFloatArrayRegion(out_min_max_arr, 0, 2, min_max);
  if (env->ExceptionCheck()) {
    env->ExceptionClear();
    return JNI_FALSE;
  }
  return JNI_TRUE;
}
