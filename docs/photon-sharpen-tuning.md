# Photon 锐化参数表

RAWmax 的默认配置使用原始第一套 Sabre 锐化响应。参考帧锐化 SNR 与合并使用同一个专业模式噪声模型，
缺省使用 AGC 48 号 `LGV50_IMX363`。锐化沿用参考帧线性 SNR
节点 **4 / 8 / 16 / 32 / 48 / 64** 和内核绝对对比度坐标。[成像配置](photon-core-imaging-tuning.md)

用户输出倍率在 `RawOutputPass` 中执行：原生融合 → 原生降噪 → 低频颜色处理 →
GuidedUpsample（含锐化）恢复原生网格 → Lanczos-3 放大并裁切／旋转。
整数低频倍率 <=1 时使用独立 Sharpen，>1 时用 GuidedUpsample。SNR 是否存在不再选择分支。
末端 1× 输出直接取像素，不经双线性过滤。融合和降噪保持原生网格。

低频倍率按 V25 `CreateProcessRawParams` 的原始指令恢复：以实际最终输出尺寸/裁切尺寸
的较大比值作为 scale，将 (0.9,1.1) 归一为 1，再计算
`level = ceil(log2f(4/scale)) > 1 ? 2 : 1`，倍率为 `1 << level`。
因此原生宽 4000、1× 输出时颜色分支宽约 1000。2× 输出时约 2000。
`MgcFinishResolution.kt` 独立管理该策略。Guide、Filmic box 和 tile 相位使用同一个倍率。
完整地址证据和原二进制对照见 [GuidedUpsample 复核](research/mgc-guided-upsample-integration.md)。

缺失 SNR 时沿用原版 EstimateSnr 的公式。没有可测 mean 和 MGC unapplied gain 时，
使用原版规定的 mean=0.18。非正方差返回 SNR=0，并选择曲线首节点，仍完成引导重建。

LinearRaw DNG 保存原生分辨率。相册 `customProperties.rawDisplayOutputScale` 保存显示倍率，
拍摄、重新编辑和 HDR 渲染均读取它。旧 DNG 缺少该字段时默认 1×，避免重复放大。
RAW 黑边裁切始终以原生像素计。分块按整张输出图的网格采样，Lanczos 支持区额外保留
3 个原生像素。HDR 采用相同的放大后 SDR 色彩和同坐标的平滑增益。

## 配置曲线

从 `imaging.sharpen.fine`、`middle` 和 `coarse` 分别调节细、中、粗频段。每个频段用参考帧 SNR `"2"`、`"8"` 和 `"16"` 作为源节点。

| 字段 | 曲线坐标 |
| --- | --- |
| `low_contrast_input` | 首个可调锚点的输入对比度 |
| `low_contrast_gain` | 首个可调锚点的输出与输入之比 |
| `main_contrast_gain` | 输入对比度为 0.02 时的输出与输入之比 |
| `high_contrast_gain` | 输入对比度为 0.03 时的输出与输入之比 |

从原点开始，三个锚点的输出值都由输入值乘以对应增益得到。锚点间线性连接，超过 0.03 后保持最后一个锚点的对比度增量，响应斜率为 1。增益 1 使该锚点的输出等于输入。增益小于 1 时压低对比度，大于 1 时增强对比度。对比度增量是输出减输入，允许为负，配置检查确保输出对比度在滑杆范围内保持非负。

默认细频在参考帧 SNR 2 的配置片段位于 `imaging` 下。

```jsonc
{
  "sharpen": {
    "fine": {
      "2": {
        "low_contrast_input": 0.006,
        "low_contrast_gain": 1.25,
        "main_contrast_gain": 2.5,
        "high_contrast_gain": 2.0
      }
    }
  }
}
```

之前的 `contrast_delta_by_reference_snr` 密集曲线仍可导入。导出通常写出生效的可读源曲线，并保留旧文件手工填写的有效密集数组及其响应。

## 共用对比度坐标

GPU 使用 **4 / 8 / 16 / 32 / 48 / 64** 六个参考帧 SNR 节点。每个频段的 18 个对比度增量对应 `photonSharpenContrastKnots` 中的固定输入坐标。

共用输入坐标为 `0, 0.0001, 0.0002, 0.0005, 0.001, 0.0015, 0.00433333, 0.008, 0.0088, 0.01, 0.014, 0.02, 0.024, 0.03, 1, 1.405, 2, 3`。

默认配置和 LMv2 p1 示例先插值源曲线的横纵坐标，再把输出相对输入的增量采样到同一张 GPU 表。LMv2 的分频锐化量已经计入源曲线。以主摄参考 SNR 16、输入对比度 0.02 为例，默认三频增量约为 `+0.084 / +0.022 / +0.008`，LMv2 为 `+0.022656 / -0.007873 / 0`。

## 曲线应用

`MgcSharpenCurveBuilder` 在 GPU 表的 SNR 节点间线性插值三个频段的对比度增量，再乘用户滑杆。低于 SNR 4 和高于 SNR 64 时取最近节点。
独立锐化与 GuidedUpsample 使用同一内核，根据绝对对比度在固定横坐标间插值增量。
超过最后一个横坐标时继续使用该处的增量，输出曲线的尾段斜率为 1。

滑杆范围为 0 到 2，默认 1。0 让三个频段成为恒等响应。已经准备低分辨率输入时，锐化强度为 0 仍执行 GuidedUpsample。
内核的 5×5 邻域过冲限幅沿用现有的 `haloSuppression` 参数。对比同一 RAW 时，输出尺寸、显示映射和滑杆应取相同值。
