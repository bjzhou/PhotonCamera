# Photon 锐化参数表

RAWmax 的默认配置使用 MGC 9.7 V25 `sharpen_default.binarypb` 的细、中、粗三频段曲线。线性 SNR
节点为 **5 / 10 / 20 / 40 / 80**，取 FinishRaw 输入的 SNR。Spatial 合成使用参考帧信号和传播到
合成输出的噪声系数计算。相册读取拍摄时保存的 SNR，外部 DNG 按其嵌入的 `NoiseProfile` 和 RAW 信号计算。
另外选择的降噪噪声模型不覆盖这份锐化坐标。[成像配置](photon-core-imaging-tuning.md)

用户输出倍率在 `RawOutputPass` 中执行：原生融合 → 原生降噪 → 低频颜色处理 →
GuidedUpsample（含锐化）恢复原生网格 → Lanczos-3 放大并裁切／旋转。
整数低频倍率 <=1 时使用独立 Sharpen，>1 时用 GuidedUpsample。SNR 是否存在不再选择分支。
末端 1× 输出直接取像素，不经双线性过滤。融合和降噪保持原生网格。

低频倍率按 V25 `CreateProcessRawParams` 的原始指令恢复：以实际最终输出尺寸/裁切尺寸
的较大比值作为 scale，将 (0.9,1.1) 归一为 1，再计算
`level = ceil(log2f(4/scale)) > 1 ? 2 : 1`，倍率为 `1 << level`。
因此原生宽 4000、1× 输出时颜色分支宽约 1000。2× 输出时约 2000。
`MgcFinishResolution.kt` 独立管理该策略。Guide、Filmic box 和 tile 相位使用同一个倍率。

缺失 SNR 时沿用原版 EstimateSnr 的公式。没有可测 mean 和 MGC unapplied gain 时，
使用原版规定的 mean=0.18。非正方差返回 SNR=0，并选择曲线首节点，仍完成引导重建。

LinearRaw DNG 保存原生分辨率。相册 `customProperties.rawDisplayOutputScale` 保存显示倍率，
拍摄、重新编辑和 HDR 渲染均读取它。旧 DNG 缺少该字段时默认 1×，避免重复放大。
RAW 黑边裁切始终以原生像素计。普通上采样使用 V25 Lanczos-3 相位表。
`imaging.super_resolution.lanczos_sharpen_by_zoom` 控制该分支的后锐化，**1× / 2× / 4×** 默认对应 **0 / 0.02 / 0.06**，按倍率插值。
锐化核在两个轴上将相邻相位的 Lanczos 核加入当前相位，支持半径从 3 扩到 4。
系数按原版量化到 Q6，其和校正到 64。分块按整图索引取相位表，并随核保留 3 或 4 个原生像素。
HDR 使用经过相同重采样的 SDR 色彩，增益仍使用双线性采样。

## 配置曲线

`imaging.sharpen.snr_curve` 在 **5 / 10 / 20 / 40 / 80** 五个 FinishRaw SNR 节点设置 `fine`、`middle`、`coarse`。每个频段可调整 `contrast_gain` 和 `detail_contrast`。镜头和传感器分组可以只覆写所需的节点或字段。`strength_scale` 乘到所用曲线上，内置 `small` 和 `medium` 分组的倍率为 1.15。

导入 `imaging.sharpen.fine`、`middle` 和 `coarse` 可启用旧格式自定义曲线。每个频段用参考帧 SNR `"2"`、`"8"` 和 `"16"` 作为源节点。只设置 `strength_scale` 时沿用当前作用域继承的曲线。

| 字段 | 曲线坐标 |
| --- | --- |
| `low_contrast_input` | 首个可调锚点的输入对比度 |
| `low_contrast_gain` | 首个可调锚点的输出与输入之比 |
| `main_contrast_gain` | 输入对比度为 0.02 时的输出与输入之比 |
| `high_contrast_gain` | 输入对比度为 0.03 时的输出与输入之比 |

从原点开始，三个锚点的输出值都由输入值乘以对应增益得到。锚点间线性连接，超过 0.03 后保持最后一个锚点的对比度增量，响应斜率为 1。增益 1 使该锚点的输出等于输入。增益小于 1 时压低对比度，大于 1 时增强对比度。对比度增量是输出减输入，允许为负，配置检查确保输出对比度在滑杆范围内保持非负。

旧格式的细频配置示例位于 `imaging` 下。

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

之前的 `contrast_delta_by_reference_snr` 密集曲线仍可导入，其六个参考帧 SNR 节点为 **4 / 8 / 16 / 32 / 48 / 64**。每个频段的 18 个对比度增量对应 `photonSharpenContrastKnots` 中的固定输入坐标。导出保留已导入的可读源曲线和密集数组。

## 曲线应用

`MgcSharpenCurveBuilder` 在相邻 SNR 节点间线性插值 V25 三个频段各自的断点横纵坐标，超出表格范围时取最近节点。
独立锐化与 GuidedUpsample 在同一内核中按每个频段实际断点插值。超过最后一个横坐标时保持该处增量，尾段斜率为 1。

V25 曲线的对比度增量乘 `strength_scale_by_resample`、用户滑杆及 `strength_scale`。`strength_scale_by_resample` 在 **1 / 2 / 4** 倍率默认对应 **1 / 0.9 / 0.7**，区间内线性插值，区间外取最近端点。`halo_attenuation` 默认为 0.15，5×5 邻域过冲限幅使用最小亮度乘 0.85、最大亮度乘 1.15。倍率超过 `halo_max_resample`（默认 2×）时旁路邻域限幅。Photon 在 GLES 浮点域应用这些参数，原版 AOT 的整数算术及量化会产生数值差异。

滑杆范围为 0 到 2，默认 1。0 让三个频段成为恒等响应。已经准备低分辨率输入时，锐化强度为 0 仍执行 GuidedUpsample。
