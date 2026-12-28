#include "dng_lens_shading.h"

#include "math_utils.h"

#include <algorithm>
#include <cmath>
#include <limits>

namespace photon {
namespace {

constexpr uint32_t kDngOpcodeFixVignetteRadial = 3;
constexpr uint32_t kDngOpcodeGainMap = 9;
constexpr uint32_t kMaxOpcodesPerList = 1024;
constexpr size_t kMaxGainMapPayloadBytes = 64u * 1024u * 1024u;
constexpr int kResampleMinColumns = 65;
constexpr int kResampleMaxDimension = 257;
constexpr uint32_t kExactGridMaxDimension = 1024;
constexpr double kGridParamEpsilon = 1e-9;
constexpr float kNoOpEpsilon = 1e-6f;

struct ParsedGainMap {
  uint32_t top = 0;
  uint32_t left = 0;
  uint32_t bottom = 0;
  uint32_t right = 0;
  uint32_t plane = 0;
  uint32_t planes = 0;
  uint32_t rowPitch = 0;
  uint32_t colPitch = 0;
  uint32_t mapPointsV = 0;
  uint32_t mapPointsH = 0;
  double mapSpacingV = 0.0;
  double mapSpacingH = 0.0;
  double mapOriginV = 0.0;
  double mapOriginH = 0.0;
  uint32_t mapPlanes = 0;
  std::vector<float> mapGain;
  int stage = 2; // 2 = OpcodeList2 (CFA 1-plane), 3 = OpcodeList3 (RGB 3-plane)
};

struct ParsedFixVignetteRadial {
  double k[5] = {0.0, 0.0, 0.0, 0.0, 0.0};
  double centerH = 0.5;
  double centerV = 0.5;
};

struct GainMapLayer {
  ParsedGainMap map;
  // For each output RGGB channel [R=0, Gr=1, Gb=2, B=3], the source mapPlane index, or -1 if
  // this opcode does not affect that channel.
  int channelMapPlane[4] = {-1, -1, -1, -1};
  bool coversFullActiveArea = false;
};

bool parseGainMapPayload(const uint8_t *payload, size_t payloadSize, int stage,
                         ParsedGainMap &out) {
  // AreaSpec (32 bytes) + GainMap header (44 bytes) = 76 bytes.
  if (payloadSize < 76) {
    return false;
  }

  size_t off = 0;
  auto readU32 = [&](uint32_t &v) {
    v = readBigEndian<uint32_t>(payload + off);
    off += 4;
  };
  auto readF64 = [&](double &v) {
    v = readBigEndian<double>(payload + off);
    off += 8;
  };

  readU32(out.top);
  readU32(out.left);
  readU32(out.bottom);
  readU32(out.right);
  readU32(out.plane);
  readU32(out.planes);
  readU32(out.rowPitch);
  readU32(out.colPitch);
  readU32(out.mapPointsV);
  readU32(out.mapPointsH);
  readF64(out.mapSpacingV);
  readF64(out.mapSpacingH);
  readF64(out.mapOriginV);
  readF64(out.mapOriginH);
  readU32(out.mapPlanes);
  out.stage = stage;

  // Match Adobe DNG SDK dng_gain_map::GetStream normalization for 1-point dimensions.
  if (out.mapPointsV == 1) {
    out.mapSpacingV = 1.0;
    out.mapOriginV = 0.0;
  }
  if (out.mapPointsH == 1) {
    out.mapSpacingH = 1.0;
    out.mapOriginH = 0.0;
  }

  const float spacingV32 = static_cast<float>(out.mapSpacingV);
  const float spacingH32 = static_cast<float>(out.mapSpacingH);
  const float originV32 = static_cast<float>(out.mapOriginV);
  const float originH32 = static_cast<float>(out.mapOriginH);

  if (out.rowPitch == 0 || out.colPitch == 0 ||
      out.mapPointsV == 0 || out.mapPointsH == 0 || out.mapPlanes == 0 ||
      !std::isfinite(spacingV32) || !std::isfinite(spacingH32) ||
      spacingV32 <= 0.0f || spacingH32 <= 0.0f ||
      !std::isfinite(originV32) || !std::isfinite(originH32)) {
    return false;
  }

  const uint64_t entryCount64 =
      static_cast<uint64_t>(out.mapPointsV) * static_cast<uint64_t>(out.mapPointsH);
  if (entryCount64 > kMaxGainMapPayloadBytes / sizeof(float)) {
    return false;
  }
  const uint64_t totalFloats64 = entryCount64 * static_cast<uint64_t>(out.mapPlanes);
  if (totalFloats64 > kMaxGainMapPayloadBytes / sizeof(float)) {
    return false;
  }
  const size_t expectedDataBytes = static_cast<size_t>(totalFloats64 * sizeof(float));
  if (expectedDataBytes != payloadSize - 76) {
    return false;
  }

  out.mapGain.resize(static_cast<size_t>(totalFloats64));
  for (size_t i = 0; i < out.mapGain.size(); ++i) {
    const float value = readBigEndian<float>(payload + off);
    off += 4;
    if (!std::isfinite(value)) {
      return false;
    }
    out.mapGain[i] = std::max(value, 0.0f);
  }

  return true;
}

bool parseFixVignetteRadialPayload(const uint8_t *payload, size_t payloadSize,
                                   ParsedFixVignetteRadial &out) {
  // 5 radial polynomial coefficients + optical center (h, v), all big-endian IEEE 754 doubles.
  if (payloadSize != 7 * sizeof(double)) {
    return false;
  }
  bool nonZero = false;
  for (int i = 0; i < 5; ++i) {
    out.k[i] = readBigEndian<double>(payload + static_cast<size_t>(i) * 8);
    if (!std::isfinite(out.k[i])) {
      return false;
    }
    if (std::abs(out.k[i]) > 1e-12) {
      nonZero = true;
    }
  }
  out.centerH = readBigEndian<double>(payload + 40);
  out.centerV = readBigEndian<double>(payload + 48);
  if (!std::isfinite(out.centerH) || !std::isfinite(out.centerV)) {
    return false;
  }
  return nonZero;
}

void parseOpcodeList(const uint8_t *data, size_t len, int stage,
                     std::vector<ParsedGainMap> &outGainMaps,
                     std::vector<ParsedFixVignetteRadial> &outVignettes) {
  if (!data || len < 4) {
    return;
  }
  const uint32_t opcodeCount =
      std::min<uint32_t>(readBigEndian<uint32_t>(data), kMaxOpcodesPerList);
  size_t offset = 4;
  for (uint32_t i = 0; i < opcodeCount; ++i) {
    if (offset + 16 > len) {
      return;
    }
    const uint32_t opcodeId = readBigEndian<uint32_t>(data + offset);
    // version at offset + 4, flags at offset + 8
    const uint32_t payloadSize = readBigEndian<uint32_t>(data + offset + 12);
    offset += 16;
    if (payloadSize > len - offset) {
      return;
    }

    const uint8_t *payload = data + offset;
    if (opcodeId == kDngOpcodeGainMap) {
      ParsedGainMap gainMap;
      if (parseGainMapPayload(payload, payloadSize, stage, gainMap)) {
        outGainMaps.push_back(std::move(gainMap));
      }
    } else if (stage == 3 && opcodeId == kDngOpcodeFixVignetteRadial) {
      ParsedFixVignetteRadial vignette;
      if (parseFixVignetteRadialPayload(payload, payloadSize, vignette)) {
        outVignettes.push_back(vignette);
      }
    }

    offset += payloadSize;
  }
}

bool buildGainMapLayer(ParsedGainMap &&gainMap, int activeWidth, int activeHeight,
                       const DngCfaChannelResolver &cfaChannelAt,
                       GainMapLayer &outLayer) {
  if (gainMap.bottom <= gainMap.top || gainMap.right <= gainMap.left) {
    return false;
  }
  if (gainMap.top >= static_cast<uint32_t>(activeHeight) ||
      gainMap.left >= static_cast<uint32_t>(activeWidth)) {
    return false;
  }
  if (gainMap.planes == 0) {
    return false;
  }

  outLayer = GainMapLayer{};
  bool affectsAnyChannel = false;

  if (gainMap.stage == 2) {
    // Stage 2 CFA image has 1 plane (buffer.Planes() == 1).
    // Per Adobe DNG SDK dng_opcode_GainMap::ProcessArea:
    //   for (plane = areaSpec.Plane(); plane < areaSpec.Plane() + areaSpec.Planes() &&
    //        plane < buffer.Planes(); ++plane)
    //     mapPlane = min(plane, fGainMap->Planes() - 1);
    if (gainMap.plane > 0) {
      return false;
    }
    const int mapPlane = 0;

    if (gainMap.rowPitch == 1 && gainMap.colPitch == 1) {
      for (int ch = 0; ch < 4; ++ch) {
        outLayer.channelMapPlane[ch] = mapPlane;
      }
      affectsAnyChannel = true;
    } else if ((gainMap.rowPitch == 1 || gainMap.rowPitch == 2) &&
               (gainMap.colPitch == 1 || gainMap.colPitch == 2)) {
      const uint32_t rowSamples = gainMap.rowPitch == 1 ? 2u : 1u;
      const uint32_t colSamples = gainMap.colPitch == 1 ? 2u : 1u;
      for (uint32_t dy = 0; dy < rowSamples; ++dy) {
        for (uint32_t dx = 0; dx < colSamples; ++dx) {
          const int ch = cfaChannelAt(gainMap.top + dy, gainMap.left + dx);
          if (ch >= 0 && ch < 4) {
            outLayer.channelMapPlane[ch] = mapPlane;
            affectsAnyChannel = true;
          }
        }
      }
    } else {
      return false;
    }
  } else {
    // Stage 3 demosaiced RGB image has 3 planes (0=R, 1=G, 2=B).
    if (gainMap.rowPitch != 1 || gainMap.colPitch != 1) {
      return false;
    }
    const uint64_t endPlane64 =
        static_cast<uint64_t>(gainMap.plane) + static_cast<uint64_t>(gainMap.planes);
    const uint32_t endPlane = static_cast<uint32_t>(std::min<uint64_t>(endPlane64, 3u));
    for (uint32_t plane = gainMap.plane; plane < endPlane; ++plane) {
      const int mapPlane = static_cast<int>(std::min<uint32_t>(plane, gainMap.mapPlanes - 1u));
      if (plane == 0) {
        outLayer.channelMapPlane[0] = mapPlane; // R
        affectsAnyChannel = true;
      } else if (plane == 1) {
        outLayer.channelMapPlane[1] = mapPlane; // Gr
        outLayer.channelMapPlane[2] = mapPlane; // Gb
        affectsAnyChannel = true;
      } else if (plane == 2) {
        outLayer.channelMapPlane[3] = mapPlane; // B
        affectsAnyChannel = true;
      }
    }
  }

  if (!affectsAnyChannel) {
    return false;
  }

  outLayer.coversFullActiveArea =
      gainMap.top < gainMap.rowPitch &&
      gainMap.left < gainMap.colPitch &&
      static_cast<uint64_t>(gainMap.bottom) + gainMap.rowPitch >
          static_cast<uint64_t>(activeHeight) &&
      static_cast<uint64_t>(gainMap.right) + gainMap.colPitch >
          static_cast<uint64_t>(activeWidth);
  outLayer.map = std::move(gainMap);
  return true;
}

float sampleGainMapBilinear(const ParsedGainMap &gainMap, double normX, double normY,
                            int mapPlane) {
  const double mapX = (normX - gainMap.mapOriginH) / gainMap.mapSpacingH;
  const double mapY = (normY - gainMap.mapOriginV) / gainMap.mapSpacingV;

  const double maxX = static_cast<double>(gainMap.mapPointsH - 1u);
  const double maxY = static_cast<double>(gainMap.mapPointsV - 1u);
  const double fx = std::clamp(std::isfinite(mapX) ? mapX : 0.0, 0.0, maxX);
  const double fy = std::clamp(std::isfinite(mapY) ? mapY : 0.0, 0.0, maxY);

  const uint32_t x0 = static_cast<uint32_t>(std::floor(fx));
  const uint32_t y0 = static_cast<uint32_t>(std::floor(fy));
  const uint32_t x1 = std::min(x0 + 1u, gainMap.mapPointsH - 1u);
  const uint32_t y1 = std::min(y0 + 1u, gainMap.mapPointsV - 1u);
  const double tx = fx - static_cast<double>(x0);
  const double ty = fy - static_cast<double>(y0);

  auto at = [&](uint32_t sx, uint32_t sy) -> double {
    const size_t idx =
        (static_cast<size_t>(sy) * gainMap.mapPointsH + static_cast<size_t>(sx)) *
            gainMap.mapPlanes +
        static_cast<size_t>(mapPlane);
    return static_cast<double>(gainMap.mapGain[idx]);
  };

  const double top = at(x0, y0) * (1.0 - tx) + at(x1, y0) * tx;
  const double bottom = at(x0, y1) * (1.0 - tx) + at(x1, y1) * tx;
  return static_cast<float>(std::max(top * (1.0 - ty) + bottom * ty, 0.0));
}

float evaluateFixVignetteRadial(const ParsedFixVignetteRadial &vignette,
                                double pixelX, double pixelY,
                                int activeWidth, int activeHeight) {
  const double w = static_cast<double>(activeWidth);
  const double h = static_cast<double>(activeHeight);
  const double centerX = vignette.centerH * w;
  const double centerY = vignette.centerV * h;
  const double maxDx = std::max(std::abs(centerX), std::abs(w - centerX));
  const double maxDy = std::max(std::abs(centerY), std::abs(h - centerY));
  const double maxRadiusSq = maxDx * maxDx + maxDy * maxDy;
  if (!(maxRadiusSq > 0.0)) {
    return 1.0f;
  }
  const double dx = pixelX - centerX;
  const double dy = pixelY - centerY;
  const double r2 = std::clamp((dx * dx + dy * dy) / maxRadiusSq, 0.0, 1.0);
  double sum = 0.0;
  for (int i = 4; i >= 0; --i) {
    sum = r2 * (vignette.k[i] + sum);
  }
  const double gain = 1.0 + sum;
  if (!std::isfinite(gain) || gain <= 0.0) {
    return 0.0f;
  }
  return static_cast<float>(gain);
}

bool canUseExactGridFastPath(const std::vector<GainMapLayer> &layers,
                             const std::vector<ParsedFixVignetteRadial> &vignettes) {
  if (layers.empty() || !vignettes.empty()) {
    return false;
  }
  const ParsedGainMap &ref = layers[0].map;
  if (ref.mapPointsH > kExactGridMaxDimension || ref.mapPointsV > kExactGridMaxDimension) {
    return false;
  }
  for (const auto &layer : layers) {
    if (!layer.coversFullActiveArea) {
      return false;
    }
    const ParsedGainMap &m = layer.map;
    if (m.mapPointsH != ref.mapPointsH || m.mapPointsV != ref.mapPointsV ||
        std::abs(m.mapOriginH - ref.mapOriginH) > kGridParamEpsilon ||
        std::abs(m.mapOriginV - ref.mapOriginV) > kGridParamEpsilon ||
        std::abs(m.mapSpacingH - ref.mapSpacingH) > kGridParamEpsilon ||
        std::abs(m.mapSpacingV - ref.mapSpacingV) > kGridParamEpsilon) {
      return false;
    }
  }
  return true;
}

bool isNoOpPackedMap(const std::vector<float> &packed) {
  for (float v : packed) {
    if (std::abs(v - 1.0f) > kNoOpEpsilon) {
      return false;
    }
  }
  return true;
}

} // namespace

bool buildDngLensShadingMap(const uint8_t *opcodeList2Data, size_t opcodeList2Len,
                            const uint8_t *opcodeList3Data, size_t opcodeList3Len,
                            int activeWidth, int activeHeight,
                            const DngCfaChannelResolver &cfaChannelAt,
                            DngLensShadingResult &outResult) {
  outResult = DngLensShadingResult{};
  if (activeWidth <= 0 || activeHeight <= 0 || !cfaChannelAt) {
    return false;
  }

  std::vector<ParsedGainMap> rawGainMaps;
  std::vector<ParsedFixVignetteRadial> vignettes;
  parseOpcodeList(opcodeList2Data, opcodeList2Len, 2, rawGainMaps, vignettes);
  parseOpcodeList(opcodeList3Data, opcodeList3Len, 3, rawGainMaps, vignettes);

  std::vector<GainMapLayer> layers;
  layers.reserve(rawGainMaps.size());
  for (auto &rawMap : rawGainMaps) {
    GainMapLayer layer;
    if (buildGainMapLayer(std::move(rawMap), activeWidth, activeHeight, cfaChannelAt, layer)) {
      if (layer.map.stage == 2) {
        outResult.stage2GainMapCount++;
      } else {
        outResult.stage3GainMapCount++;
      }
      layers.push_back(std::move(layer));
    }
  }
  outResult.stage3VignetteCount = static_cast<int>(vignettes.size());

  if (layers.empty() && vignettes.empty()) {
    return false;
  }

  if (canUseExactGridFastPath(layers, vignettes)) {
    const ParsedGainMap &ref = layers[0].map;
    const uint32_t mapWidth = ref.mapPointsH;
    const uint32_t mapHeight = ref.mapPointsV;
    std::vector<float> packed(static_cast<size_t>(mapWidth) * mapHeight * 4u, 1.0f);

    for (const auto &layer : layers) {
      const ParsedGainMap &m = layer.map;
      for (uint32_t y = 0; y < mapHeight; ++y) {
        for (uint32_t x = 0; x < mapWidth; ++x) {
          const size_t pointIdx = static_cast<size_t>(y) * mapWidth + x;
          const size_t srcBase = pointIdx * m.mapPlanes;
          const size_t dstBase = pointIdx * 4u;
          for (int ch = 0; ch < 4; ++ch) {
            const int mapPlane = layer.channelMapPlane[ch];
            if (mapPlane >= 0) {
              packed[dstBase + static_cast<size_t>(ch)] *=
                  m.mapGain[srcBase + static_cast<size_t>(mapPlane)];
            }
          }
        }
      }
    }

    if (isNoOpPackedMap(packed)) {
      return false;
    }

    outResult.width = static_cast<int>(mapWidth);
    outResult.height = static_cast<int>(mapHeight);
    outResult.grid[0] = static_cast<float>(ref.mapOriginH);
    outResult.grid[1] = static_cast<float>(ref.mapOriginV);
    outResult.grid[2] = static_cast<float>(ref.mapSpacingH);
    outResult.grid[3] = static_cast<float>(ref.mapSpacingV);
    outResult.grid[4] = 0.0f;
    outResult.grid[5] = 0.0f;
    outResult.grid[6] = static_cast<float>(activeWidth);
    outResult.grid[7] = static_cast<float>(activeHeight);
    outResult.packed = std::move(packed);
    outResult.usedExactGrid = true;
    return true;
  }

  // Unified resampling path for heterogeneous grids, partial AreaSpecs, or FixVignetteRadial.
  int outWidth = 0;
  int outHeight = 0;
  bool needsDenseGrid = !vignettes.empty();
  for (const auto &layer : layers) {
    outWidth = std::max(outWidth, static_cast<int>(layer.map.mapPointsH));
    outHeight = std::max(outHeight, static_cast<int>(layer.map.mapPointsV));
    if (!layer.coversFullActiveArea) {
      needsDenseGrid = true;
    }
  }
  if (needsDenseGrid) {
    const int denseCols = kResampleMinColumns;
    const int denseRows = std::max(
        2, static_cast<int>(std::lround(
               (denseCols - 1) * static_cast<double>(activeHeight) / activeWidth)) +
               1);
    outWidth = std::max(outWidth, denseCols);
    outHeight = std::max(outHeight, denseRows);
  }
  outWidth = std::clamp(outWidth, 1, kResampleMaxDimension);
  outHeight = std::clamp(outHeight, 1, kResampleMaxDimension);

  std::vector<float> packed(static_cast<size_t>(outWidth) * outHeight * 4u, 1.0f);
  for (int y = 0; y < outHeight; ++y) {
    const double normY = outHeight > 1 ? static_cast<double>(y) / (outHeight - 1) : 0.5;
    const double pixelY = normY * activeHeight;
    for (int x = 0; x < outWidth; ++x) {
      const double normX = outWidth > 1 ? static_cast<double>(x) / (outWidth - 1) : 0.5;
      const double pixelX = normX * activeWidth;
      float *dst = packed.data() + (static_cast<size_t>(y) * outWidth + x) * 4u;

      for (const auto &layer : layers) {
        const ParsedGainMap &m = layer.map;
        if (!layer.coversFullActiveArea) {
          if (pixelX < static_cast<double>(m.left) || pixelX > static_cast<double>(m.right) ||
              pixelY < static_cast<double>(m.top) || pixelY > static_cast<double>(m.bottom)) {
            continue;
          }
        }
        float cachedByPlane[4] = {};
        bool hasCachedPlane[4] = {false, false, false, false};
        for (int ch = 0; ch < 4; ++ch) {
          const int mapPlane = layer.channelMapPlane[ch];
          if (mapPlane < 0) {
            continue;
          }
          float gain;
          if (mapPlane < 4 && hasCachedPlane[mapPlane]) {
            gain = cachedByPlane[mapPlane];
          } else {
            gain = sampleGainMapBilinear(m, normX, normY, mapPlane);
            if (mapPlane < 4) {
              cachedByPlane[mapPlane] = gain;
              hasCachedPlane[mapPlane] = true;
            }
          }
          dst[ch] *= gain;
        }
      }

      for (const auto &vignette : vignettes) {
        const float gain = evaluateFixVignetteRadial(vignette, pixelX, pixelY,
                                                     activeWidth, activeHeight);
        dst[0] *= gain;
        dst[1] *= gain;
        dst[2] *= gain;
        dst[3] *= gain;
      }
    }
  }

  if (isNoOpPackedMap(packed)) {
    return false;
  }

  outResult.width = outWidth;
  outResult.height = outHeight;
  outResult.grid[0] = 0.0f;
  outResult.grid[1] = 0.0f;
  outResult.grid[2] = outWidth > 1 ? 1.0f / static_cast<float>(outWidth - 1) : 1.0f;
  outResult.grid[3] = outHeight > 1 ? 1.0f / static_cast<float>(outHeight - 1) : 1.0f;
  outResult.grid[4] = 0.0f;
  outResult.grid[5] = 0.0f;
  outResult.grid[6] = static_cast<float>(activeWidth);
  outResult.grid[7] = static_cast<float>(activeHeight);
  outResult.packed = std::move(packed);
  outResult.usedExactGrid = false;
  return true;
}

} // namespace photon
