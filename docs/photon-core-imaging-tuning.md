# Photon RAW 成像调参配置

融合、重建、降噪和最终锐化的两套配置位于 [PhotonCoreImagingTuning.kt](../app/src/main/java/com/hinnka/mycamera/processor/PhotonCoreImagingTuning.kt)。

## 共用细节调参节点

两档 RAWmax 降噪与最终锐化都使用 `photonDetailSnrNodes` 的 **4 / 8 / 16 / 32 / 48 / 64**。节点间线性插值，范围外取端点。降噪和锐化分别使用各自阶段的 SNR，两档在同一阶段使用同一计算口径。

| 查表阶段 | 统一 SNR 口径 |
| --- | --- |
| RAWmax 默认降噪 | FinishRaw 输入的融合后实测 SNR。无法测量时，使用参考帧 Camera2 SNR × √合成帧数。 |
| RAWmax 最终锐化 | 参考帧信号和 Camera2 噪声。Camera2 系数缺失时使用现有 Pixel 8 Pro 标定。 |

`denoise.rawMax` 的 `sabreLuma`、`spatialLuma`、`chroma` 都是与 SNR 节点一一对应的五层绝对参数，由细到粗。换算时先用原始 SNR 查资产并应用 Sabre 覆盖，再乘旧逐层倍率。AGC 的 0.3125 绝对回混最后写入。运行时只对强度应用 RAWmax 亮度 / 色度滑杆。单张 RAW 和 Bitmap 调整走共用默认资产。

例如，Sabre 在 SNR 48 使用以下参数。

| 参数 | Photon | AGC 清晰明亮 |
| --- | --- | --- |
| 五层亮度强度 | 0.303 / 0.125 / 0.09375 / 0.1428125 / 0.03125 | 0.265625 / 0.125 / 0.09375 / 0.1428125 / 0.03125 |
| 五层色度强度 | 0.625 / 0.5 / 0.5 / 0.1 / 0.125 | 同左 |
| 五层亮度回混 | 每层 0.3125 | 同左 |

两档锐化共用 SNR 与局部对比度坐标，各自定义三个频段相对输入对比度的增量。用户锐化滑杆缩放该增量。[锐化参数表](photon-sharpen-tuning.md)

新节点由原曲线重采样，旧折点之间的插值响应会变化。旧 DNG 的 SNR 提示按原值读取。

## 参与成像的独立参数

| 项目 | Photon | AGC 清晰明亮主镜头 |
| --- | --- | --- |
| Sabre 弱纹理核展宽阈值 | −1 | −1 |
| Sabre 协方差相干性缩放 | 0.05 | 0.05 |
| Sabre 方向核缩放 | 有效 SNR 14/24/28/36 对应 0.33/0.28/0.28/0.25 | 有效 SNR 7.2/14.4 对应 0.33/0.25 |
| Sabre 过滤 RGB 参考引导的 SNR 上限 | 22 | 10 |
| Sabre Resolve 绿色相位差保留 | 参考帧 SNR 22/40/80 对应 0/0.5/1 | 参考帧 SNR 5/20/40 对应 0/0.5/1 |
| Sabre Resolve 覆盖混合端点 | 8 帧以内采用等效覆盖 3/4，20 帧采用 8/14，中间按总帧数插值 | 等效覆盖 3/4 |
| RAWmax 拍摄噪声档案 | Camera2 | GC02M1 / LMI Pro（AGC 26） |
| RAWmax 降噪滤波方差 | 传播模型 | 传播模型 |
| Sabre 合并噪声谱缩放 | 1 | 0.5 |
| 降噪频率响应常量 | 6.5、−1 | 6.5、−1 |

同一组 20 帧素材的参考帧 #275 在 Camera2 与 AGC 模型下的 SNR 分别为 19.9573 和 10.1980。Photon 的合并和重建节点以 Camera2 实测口径标定。当前素材覆盖 ISO 117 的静态场景。

降噪阈值的方差同时取决于绝对强度的平方、滤波噪声模型与各频带的谱能量。噪声模型和频率响应独立可查。经典 Sabre 归一化合并相关谱，将其幅度平方计入 shot/read 系数。AGC 的 0.5 产生 0.25 倍方差。传播参数继续负责滤波和 DNG 噪声元数据。

## 噪声模型数据

系统档使用 Camera2 `SENSOR_NOISE_PROFILE`，缺失时回退 Pixel 8 Pro。以下为通过通用 `.c` 解析器加载的可选档案。

| AGC 编号 | 文件 | 模拟增益 ISO 分界 |
| --- | --- | --- |
| 26 | `noise_profiles/GC02M1_LMIPRO.c` | 600 |
| 48 | `noise_profiles/LGV50_IMX363.c` | 800 |
| 70 | `noise_profiles/GalaxyM51_SLSI_GC5035_54.c` | 800 |

合并 DNG 保存已传播的系数。显影继续使用文件携带的噪声模型。
