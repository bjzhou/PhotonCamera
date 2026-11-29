#ifndef PHOTON_JPEG_R_ENCODER_H
#define PHOTON_JPEG_R_ENCODER_H

#include <array>
#include <cstddef>
#include <string>

namespace photon {

struct JpegRGainmapMetadata {
  std::array<float, 3> ratio_min{};
  std::array<float, 3> ratio_max{};
  std::array<float, 3> gamma{};
  std::array<float, 3> epsilon_sdr{};
  std::array<float, 3> epsilon_hdr{};
  float display_ratio_sdr = 1.0f;
  float display_ratio_hdr = 1.0f;
  bool use_base_color_space = true;
};

bool writeJpegToFd(int output_fd, const unsigned char *data, size_t size);

size_t packageJpegR(unsigned char *base_jpeg, size_t base_size,
                    unsigned char *gainmap_jpeg, size_t gainmap_size,
                    int output_fd, int base_color_gamut,
                    const JpegRGainmapMetadata &metadata, std::string *error);

bool isJpegRFile(const char *path);

} // namespace photon

#endif // PHOTON_JPEG_R_ENCODER_H
