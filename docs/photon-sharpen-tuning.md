# Photon 锐化参数表

RAWmax 拍摄按传感器组选择锐化响应。参考帧锐化 SNR 与合并使用同一个专业模式噪声模型，
默认是 AGC 48 号 `LGV50_IMX363`。没有组标记的历史照片使用 LMv2 中底档锐化。所有配置共享参考帧线性 SNR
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

## 共用对比度坐标

`photonSharpenContrastKnots` 记录相邻亮度差绝对值的横坐标。三个频段取未抽取金字塔中的亮度差。
每个 SNR 节点的 `band0ContrastDelta`、`band1ContrastDelta` 和 `band2ContrastDelta` 按共用坐标存储**输出对比度相对输入的增量**。
增量为零时保持本频段对比度，正值增强，负值抑制。同一横坐标的数值可直接比较。

LMv2 选择 AGC 第一套 Sabre 曲线，原始参考 SNR 为 2 / 8 / 16。先插值原始曲线的横纵坐标，再在共用坐标采样。
V7 实际使用 0.02 和 0.03 作为主对比度和高对比度坐标。三个槽位的前两频段锐化量分别由配置写入，第三频段保持零增量。
运行时在固定对比度坐标上对六个 SNR 节点的增量线性插值，低于 SNR 4 和高于 SNR 64 取最近节点。

## 曲线应用

`MgcSharpenCurveBuilder` 在 SNR 节点间插值三个频段的对比度增量，再乘用户滑杆。
独立锐化与 GuidedUpsample 使用同一内核，根据绝对对比度在固定横坐标间插值增量。
超过最后一个横坐标时继续使用该处的增量，输出曲线的尾段斜率为 1。

滑杆范围为 0 到 2，默认 1。0 让三个频段成为恒等响应。已经准备低分辨率输入时，锐化强度为 0 仍执行 GuidedUpsample。
内核的 5×5 邻域过冲限幅沿用现有的 `haloSuppression` 参数。对比同一 RAW 时，输出尺寸、显示映射和滑杆应取相同值。
