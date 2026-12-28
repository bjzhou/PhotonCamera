#pragma once

#include <cstddef>
#include <cstdint>
#include <functional>
#include <vector>

namespace photon {

struct DngLensShadingResult {
  int width = 0;
  int height = 0;
  // [originH, originV, spacingH, spacingV, boundsLeft, boundsTop, boundsRight, boundsBottom]
  float grid[8] = {0.0f, 0.0f, 1.0f, 1.0f, 0.0f, 0.0f, 1.0f, 1.0f};
  // RGGB-ordered float4 per grid point: [R, Gr, Gb, B]
  std::vector<float> packed;
  bool usedExactGrid = false;
  int stage2GainMapCount = 0;
  int stage3GainMapCount = 0;
  int stage3VignetteCount = 0;
};

// Maps an active-area CFA coordinate (row, col) to the packed RGGB output channel index:
// 0 = R, 1 = Gr, 2 = Gb, 3 = B. Return -1 if invalid.
using DngCfaChannelResolver = std::function<int(uint32_t row, uint32_t col)>;

// Parses DNG OpcodeList2 (Stage 2 CFA domain) and OpcodeList3 (Stage 3 RGB domain)
// vignetting / lens-shading opcodes (GainMap opcode 9 and FixVignetteRadial opcode 3)
// and builds a combined RGGB float4 lens shading map compatible with the GPU demosaic
// pipeline.
//
// Pass opcodeList2Data = nullptr / opcodeList2Len = 0 when Stage 2 opcodes were already
// applied to the unpacked pixels by the DNG SDK.
bool buildDngLensShadingMap(const uint8_t *opcodeList2Data, size_t opcodeList2Len,
                            const uint8_t *opcodeList3Data, size_t opcodeList3Len,
                            int activeWidth, int activeHeight,
                            const DngCfaChannelResolver &cfaChannelAt,
                            DngLensShadingResult &outResult);

} // namespace photon
