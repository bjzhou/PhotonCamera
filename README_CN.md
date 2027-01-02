# Photon Camera

[English](./README_EN.md) | [简体中文](./README_CN.md) | [日本語](./README_JA.md)

[![Google Play](https://img.shields.io/badge/Google%20Play-Get%20it%20on-green?logo=google-play&logoColor=white)](https://play.google.com/store/apps/details?id=com.hinnka.mycamera)

Photon Camera 是一款专注于静态摄影的开源 Android 相机应用，旨在模拟现代数码无反相机的操作手感与画质表现。

## 🌟 核心特性

### 1. 极致的 LUT 支持
* **全格式兼容**：支持 `.cube`、`.png` (Halfs/Fulls) 及 `.xmp` 配置文件的导入与应用。
* **实时预览**：高性能着色器实现实时 LUT 滤镜预览，所见即所得。
* **自定义导入**：支持用户自行导入个性化 LUT 库，打造专属色彩风格。

### 2. 深度色彩配方 (Color Recipes)
基于专业摄影逻辑的色彩调整系统，支持多维度的参数精调：
* **基础调整**：曝光、对比度、高光、阴影、饱和度、色温、色调。
* **艺术效果**：色彩效果、晕影、颗粒、褪色、留银冲洗 (Bleach Bypass)。
* **进阶滤镜**：**HDF** (高光扩散滤镜)、色散、噪点、低像素风格。

### 3. 动图 (Motion Photos)
* **全网唯一**：针对 Android 多厂商 (小米、三星、Pixel 等) 进行深度适配的开源动图方案。
* **动态瞬间**：在拍摄照片的同时记录精彩的短视频片段。

### 4. 高速连拍
* **性能爆发**：支持高速、无上限数量限制的连拍模式。
* **实时处理**：支持连拍状态下实时挂载并应用 LUT 滤镜。

### 5. 多帧合成与超分辨率 (Computational Photography)
* **画质增强**：通过多帧堆栈合成，显著提升照片的画质表现。
* **降噪技术**：具备一定的降噪效果，并在不断优化中。

### 6. 大光圈虚化
* **AI 驱动**：使用 **Depth Anything V2** 本地深度检测模型。
* **精准测距**：提供较为准确的深度信息检测，实现自然的虚化过渡效果（持续优化中）。
* **按需下载**：模型不随安装包内置，首次启用虚拟光圈时由应用提示下载并校验。

### 7. 幻影模式 (Phantom Mode)
* **画质飞跃**：直接调用系统相机进行采集，通过挂载 Photon Camera 的 LUT 引擎，完美绕过第三方相机 API 画面质量差、锐化过度的问题。

### 8. AI 仿色 (AI Color Simulation)
* **智能色彩提取**：利用 **Google Nano Banana 2** 技术，通过分析样张快速还原并提取色彩信息，生成专属 LUT 滤镜。

## RAW 调校

通过 RAW 调校配置，可以调整专业模式和超清模式的拍摄帧数，以及 RAW 测光、噪声标定、多帧合成、降噪、锐化和超分辨率参数。两份模板均使用应用的内置配置作为初始值，注释说明了各参数的用途和取值范围。[简体中文模板](./docs/examples/raw-tuning-template.zh-CN.jsonc) · [英文模板](./docs/examples/raw-tuning-template.en.jsonc)

下载任一模板，修改后保存为 UTF-8 编码的 `.jsonc` 文件。在应用中打开 **设置 → 专业模式设置 → 配置文件 → 导入（.jsonc）**，选择文件后应用会自动启用该配置。

在 `common` 中设置通用参数，在 `lenses` 中按传感器尺寸分组或镜头的 Camera ID 覆盖所需字段。每个字段按镜头 ID、传感器尺寸分组、`common` 的顺序取值。[RAW 成像调参指南](./docs/photon-core-imaging-tuning.md)

## 🛠️ 技术框架
* **UI**: Jetpack Compose
* **相机底层**: Camera2 API
* **最低版本**: Android 11+ (minSdk 30)

## 🔨 编译

### NixOS / Nix（可复现工具链）

启用 flakes 后，`flake.nix` 提供开发 shell，内含 JDK 21 和 Android SDK（platform 36、build-tools 35.0.0、NDK 29、CMake 3.22.1）。Gradle 由项目 wrapper 提供，无需单独安装：

```bash
nix develop
./gradlew assembleDefaultDebug      # debug APK
```

debug APK 可与已安装的 Photon Camera 共存（包名 `com.hinnka.mycamera.debug`）。

> **注意：** Gradle daemon 需要 JDK 21。项目的 daemon JVM 条件原固定为 Amazon Corretto，现已放宽为任意 JDK 21：因为 Corretto 自动下载（foojay）在 NixOS 上无法解压。

### Release 构建（视频性能必需）

debug 版本录制视频有明显卡顿（相机输入帧率不足），release 版本在所有帧率下均流畅。判断录制性能时请使用 release 构建。本地签名 release APK：

```bash
keytool -genkeypair -v -keystore app/release-local.keystore \
  -alias photon -keyalg RSA -keysize 2048 -validity 10000 \
  -storepass photonlocal -keypass photonlocal -dname "CN=Local Test"

./gradlew assembleDefaultRelease \
  -PRELEASE_STORE_FILE=release-local.keystore \
  -PRELEASE_STORE_PASSWORD=photonlocal \
  -PRELEASE_KEY_ALIAS=photon \
  -PRELEASE_KEY_PASSWORD=photonlocal
# APK: app/build/outputs/apk/default/release/app-default-release.apk
```

本地签名的 release 与官方构建包名相同，直接安装会替换已安装的版本（需先卸载）。若要与官方 Photon Camera **并行安装**，可临时在 `app/build.gradle.kts` 的 `release` build type 中添加应用 ID 后缀：

```kotlin
applicationIdSuffix = ".localtest"
```

重新编译并安装——它会作为独立应用出现（`com.hinnka.mycamera.localtest`，拥有独立设置）。测试完成后移除该行即可。

## 🤝 贡献与反馈
本项目欢迎各种形式的贡献！如果你有任何问题或建议，请提交 Issue。

## 📄 许可证
除仓库中已单独注明许可的第三方组件、模型、字体、LUT 与其他素材外，Photon Camera 的项目源代码采用 [Apache License 2.0](./LICENSE) 许可。

## 💰 捐赠
如果你觉得这个项目对你有帮助，欢迎请作者打赏一杯咖啡！

<img src="./doc/alipay_qr.webp" width="300" alt="Alipay QR Code">

## 交流

QQ群(光子相机): 569605452
