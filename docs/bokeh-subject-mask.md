# Lightroom Lens Blur 深度渲染

计算光圈默认使用 Depth Anything V3（DA3）提供深度。相册虚化面板支持按需下载 Apple Depth Pro 2，下载时提示用途限于非商业科学研究和学术开发。两款模型的输入和输出空间尺寸均为 504 × 896。DA3 将正深度取倒数，Depth Pro 2 直接输出逆深度，两者归一化后使用同一套主体选择与渲染链。 [DepthEstimator.kt](../app/src/main/java/com/hinnka/mycamera/ml/DepthEstimator.kt) · [Depth Pro 2 模型与许可](https://huggingface.co/Binjia/depth-pro-2-b-litert)

检出人脸后，应用使用 Vakunov 和 portrait matte 提取人像覆盖区域。其余场景用焦段、深度边缘和 RGB 生成局部焦内覆盖率。GPU 以原图尺寸完成深度细化和合成，部分半径区间在半分辨率散射。 [DepthBokehProcessor.kt](../app/src/main/java/com/hinnka/mycamera/processor/DepthBokehProcessor.kt) · [OglBokehProcessor.kt](../app/src/main/java/com/hinnka/mycamera/processor/OglBokehProcessor.kt)

## 处理链

1. **深度与焦段。** 所选模型提供基础深度及主体定位。自动选焦在人像蒙版内按 alpha 加权统计 p2 和 p98，其余场景使用深度图的连通主体或近景焦段。手动点选使用原图 2×2 矩形内有效深度的 p1 和 p99。人像合成另按高覆盖像素的深度加权中位数估计主体代表深度。基础深度经过 RGB 导向滤波和不连续性加权中值。 [DepthBokehSubject.kt](../app/src/main/java/com/hinnka/mycamera/processor/DepthBokehSubject.kt) · [PortraitBokehDepth.kt](../app/src/main/java/com/hinnka/mycamera/processor/PortraitBokehDepth.kt) · [LensBlurFocalRange.kt](../app/src/main/java/com/hinnka/mycamera/processor/LensBlurFocalRange.kt)
2. **弥散圆与锐利覆盖率。** 每个散射域生成有符号 CoC，焦前为负，焦后为正。焦后扩散沿用 Lightroom 的高斯卷积。人像渲染按 MGC 的 `0.10/0.25` 像素半径反查梯形焦段，再结合原始 matte 生成锐利覆盖率。通用焦区在跨焦段的深度不连续处生成三值蒙版，用局部焦内和焦外 RGB 估计边缘覆盖率，并以对应焦外层的深度计算散射。连续深度区域直接按基础深度计算。半分辨率散射域聚合原图 2×2 对应的覆盖率。高光引导使用 L*、5×5 LoG、7×7 圆盘膨胀和 tanh 加权。 [LensBlurFocalMatte.kt](../app/src/main/java/com/hinnka/mycamera/processor/LensBlurFocalMatte.kt) · [BokehShaders.kt](../app/src/main/java/com/hinnka/mycamera/processor/BokehShaders.kt)
3. **PSF 散射与合成。** 最大虚化半径为原图长边的 2%，上限 300 像素。长边大于 2016 像素时，部分半径进入半分辨率散射域。虚化源按锐利覆盖率的补量预乘，半分辨率取色在降采样前应用该权重。焦前光斑、按覆盖率预乘的锐利原图和焦后光斑依次写入场景累加器，最后归一化颜色。 [LensBlurPsfBank.kt](../app/src/main/java/com/hinnka/mycamera/processor/LensBlurPsfBank.kt) · [OglBokehProcessor.kt](../app/src/main/java/com/hinnka/mycamera/processor/OglBokehProcessor.kt)
4. **光圈与风格。** f/1.2 对应 Lightroom Blur Amount 100，其他可用光圈按 `min(1.2 / fNumber, 1) × 100` 换算。旋焦、自然和泡泡共用 基础深度及上述散射和合成。旋焦在图像中心使用圆形瞳孔，离轴后逐渐沿切向拉伸并沿径向压缩，最强形变为 0.55 倍径向尺度和 1.8 倍切向尺度。离轴距离以图像短边归一化，使横图和竖图采用同一尺度。自然和泡泡分别采用 Lightroom 的 Circle 和 Bubble 参数，泡泡使用 80% 的球面像差。 [LensBlurParams.kt](../app/src/main/java/com/hinnka/mycamera/processor/LensBlurParams.kt) · [BokehShaders.kt](../app/src/main/java/com/hinnka/mycamera/processor/BokehShaders.kt) · [BokehStyle.kt](../app/src/main/java/com/hinnka/mycamera/processor/BokehStyle.kt)

## 模型契约

| 模型或路径 | 处理的数据 |
| --- | --- |
| Lightroom 焦点蒙版精修 | 接收 RGB 和任意焦平面的 trimap。Trimap 的 0.5 表示待精修的未知区域，输出 alpha 供分层深度链使用。 |
| App 通用焦区精修 | 在模型深度网格上按局部焦内与焦外颜色拟合 RGB 混色方程。未知边缘用原图 RGB 引导的 3×3 联合双边上采样生成原图尺寸的 alpha，焦外深度和边界权重沿用双线性采样。Adobe 的分层路径使用深度学习抠图。 |
| Portrait matte | 接收 `[1,1024,768,3]` 的 FP32 sRGB 和 `[1,1024,768,1]` 的粗 alpha，使用 `Identity_1` 的 `[1,1024,768,1]` 精修输出。已摆正的静态照片等比缩放到输入左上角，未使用的 RGB 和引导区域填 0，推理后从同一矩形取回有效蒙版。 [SharedPortraitMatteEstimator.kt](../app/src/main/java/com/hinnka/mycamera/ml/SharedPortraitMatteEstimator.kt) · [portrait_matte.tflite](../app/src/main/assets/portrait_matte/portrait_matte.tflite) |

应用使用 BlazeFace 检出的人脸位置构造 Vakunov 引导。Vakunov 接收 `256×256` 四通道张量，包括 RGB 和脸部热图，并向精修模型提供软蒙版。有脸部定位时，语义引导失败后使用深度图生成的粗蒙版。图像有效区域内存在 `alpha ≥ 0.5` 作为蒙版检出条件。通过验收的精修 alpha 量化为 8 位，并用线性插值映射到原图。 [PortraitSegmentationEstimator.kt](../app/src/main/java/com/hinnka/mycamera/ml/PortraitSegmentationEstimator.kt)

未检出人脸时，应用跳过 Vakunov 和 portrait matte，直接用所选深度模型的结果确定焦段并渲染虚化。连通前景跨越较宽深度时，自动对焦从最多 0.5 宽的视差窗口中选择样本最多的一段。候选评分按该焦段内的面积和深度边界重新计算，再对最终焦段端点量化。 [SharedPortraitMatteEstimator.kt](../app/src/main/java/com/hinnka/mycamera/ml/SharedPortraitMatteEstimator.kt) · [DepthBokehSubject.kt](../app/src/main/java/com/hinnka/mycamera/processor/DepthBokehSubject.kt)

Portrait matte 优先尝试 LiteRT FP32 GPU，GPU 加载、编译或推理失败时用 CPU/XNNPACK 完成同一轮。首轮检出后优先扩大整主体裁切，近景构图中则可在已检出主体的头部做局部精修。二次推理在裁切区域内重新取得语义引导，缺少局部语义引导时使用整图精修蒙版。验收覆盖主体一致性及人工裁切边界。合格的局部蒙版以原生分辨率采样，并在人工裁切边缘与全图蒙版平滑合并。代表主体深度按全图蒙版估计。 [GPU 模型](../app/src/main/java/com/hinnka/mycamera/ml/PortraitMatteGpuModel.kt) · [裁切规划](../app/src/main/java/com/hinnka/mycamera/ml/PortraitMatteRefinement.kt)

MGC v25 的原生证据对应 `libgcastartup.so`。`0x29CE0EC` 和 `0x461B250` 处理静态照片输入的等比缩放与填充。`0x29CBE04` 将模型输出按 `255` 缩放为 `CV_8U`，`0x29CC17C` 使用三角核线性重采样。`0x45E1CD4` 把视差与焦段中点按 matte 混合。`0x45DA510` 将原始 matte 和视差焦段覆盖率取较大值，`0x45D525C` 将锐利原图预乘后合成在失焦前景与背景之间。

## 参考证据与实现边界

下列地址对应提供的 `com.adobe.lrmobile/arm64-v8a/libLrAndroid.so`，可用 `llvm-nm --dynamic --demangle` 和 `llvm-objdump` 复核。

| 阶段 | 原生符号或地址 |
| --- | --- |
| 单层与分层深度 | `CachedCreateWarpedRefinedBaseDepthMap`（`0x2c84614`）、`CachedCreateWarpedRefinedLayeredDepthMap`（`0x2c87f0c`）、`ComputeBaseFocalMatte` 内的 trimap 和 matting 调用（`0x2f48dec`、`0x2f49030`） |
| 导向滤波、焦段与中值 | `masking_ai::fast_guided_filter`（`0x36ab91c`）、`GetAreaDepthRangeFromNegative`（`0x2c89ea4`）、`cr_stage_refine_depth::Process_32`（`0x2c81c84`） |
| 自动主体与焦段统计 | `GetSenseiSubjectDepthRangeFromNegative`（`0x2c88e68`）及 `GetDepthRangeFromMaskAndDepth`（`0x2c89088`） |
| 单通道 CoC 与散射域 | `ComputeDefocusValuesForDepthParams`（`0x2c82c8c`）、单通道 CoC 与扩散（`0x2f35938`）、`AppendStage_LensBlur`（`0x2f39c48`） |
| 高光引导 | `CachedCreateBaseHighlightGuide`（`0x2f52244`）、`cr_stage_luminance::Process_32`（`0x2f54cc8`）、`cr_stage_highlight_guide::Process_32`（`0x2f515e8`） |
| PSF 与合成 | `ComputePsf`（`0x2f56fb8`）、`cr_stage_lens_blur::Splat`（`0x2f33cf0`）、`AlphaBlendRev`（`0x2f36f38`）、`AlphaNormalizeScene`（`0x2f37ae8`） |
| Lightroom 移动端 Cat eye 参考 | `ApplyBokehPreset`（`0x2f26804`）的预设 5 使用 CatEyeAmount 80、CatEyeScale 100。`RefLensBlurScatterCateyeWeightedChunkyRGBA32`（`0x334a7a8`）使用偏移圆盘裁切。PhotonCamera 的旋焦走上文的切向瞳孔形变。 |

这套实现以应用交给渲染器的 Bitmap 为颜色输入。Lightroom 原生链可在线性 ProPhoto 或相机色域处理像素，并从自己的深度模型或嵌入深度取得数据。基础深度、Bitmap 色域与传递函数、GPU 半精度纹理及定点散射累加均会影响输出。手动对焦使用原图坐标系的点选矩形，对应 Camera Raw 的原尺寸点选方式。Lightroom Mobile 的取样矩形随视口和金字塔层级变化。逐像素一致性与目标手机画质仍待验证。
