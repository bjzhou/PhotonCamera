# Photon Camera

[English](./README_EN.md) | [简体中文](./README_CN.md) | [日本語](./README_JA.md)

[![Google Play](https://img.shields.io/badge/Google%20Play-Get%20it%20on-green?logo=google-play&logoColor=white)](https://play.google.com/store/apps/details?id=com.hinnka.mycamera)

Photon Camera is an open-source Android camera application focused on static photography, designed to simulate the handling and image quality of modern mirrorless digital cameras.

## 🌟 Key Features

### 1. Advanced LUT Support
* **Multi-format Compatibility**: Supports importing and applying `.cube`, `.png` (Halfs/Fulls), and `.xmp` profile files.
* **Real-time Preview**: High-performance shaders enable real-time LUT filtering with "What You See Is What You Get" (WYSIWYG).
* **Custom Imports**: Easily import your own LUT libraries to create a unique color signature.

### 2. Deep Color Recipes
A professional-grade color adjustment system allowing fine-tuning across multiple dimensions:
* **Basic Adjustments**: Exposure, Contrast, Highlights, Shadows, Saturation, Temperature, Tint.
* **Artistic Effects**: Color effects, Vignette, Grain, Fade, Bleach Bypass.
* **Pro Filters**: **HDF** (Highlight Diffusion Filter), Dispersion, Noise, Low-pixel aesthetics.

### 3. Motion Photos
* **Industry Unique**: The only open-source project providing multi-vendor adaptation (Xiaomi, Samsung, Pixel, etc.) for Motion Photos on Android.
* **Dynamic Moments**: Capture short video clips alongside your still images.

### 4. High-Speed Burst
* **Performance Peak**: High-speed burst mode with no limit on the number of frames.
* **LUT Integration**: Supports applying LUT filters in real-time during burst sequences.

### 5. Multi-frame Synthesis & Super Resolution
* **Quality Enhancement**: Enhances image quality through advanced multi-frame stacking.
* **Noise Reduction**: Provides effective noise reduction while focusing on preserving natural details.

### 6. Large Aperture Bokeh
* **AI-Driven**: Uses the local **Depth Anything V2** depth-estimation model.
* **Precise Depth**: Offers accurate depth sensing for natural background blur transitions (ongoing refinements).
* **On-demand Download**: The model is not bundled in the APK. The app prompts for a verified download when virtual aperture is first enabled.

### 7. Phantom Mode
* **Raw Quality**: Directly bridges with the system camera for image capture while applying Photon Camera's LUT engine. This bypasses the typical "bad image quality" and "over-sharpening" issues found in standard third-party camera APIs.

### 8. AI Color Simulation
* **Smart Stylization**: Utilizes **Google Nano Banana 2** technology to analyze reference photos, restore original colors, and extract color profiles to generate custom LUTs.

## RAW Tuning

Use a RAW tuning configuration to adjust frame counts in Professional and Ultra HD modes, as well as RAW metering, noise calibration, multi-frame merging, denoising, sharpening, and super-resolution. Both templates start with the app's built-in values and document each parameter and the values it accepts. [English template](./docs/examples/raw-tuning-template.en.jsonc) · [Simplified Chinese template](./docs/examples/raw-tuning-template.zh-CN.jsonc)

Download either template, edit it, and save it as a UTF-8 `.jsonc` file. In the app, open **Settings → Professional mode settings → Configuration File → Import (.jsonc)** and select the file. The app applies it automatically after import.

Set shared values in `common` and use `lenses` to override individual fields by sensor size group or Camera ID. The app looks up each field in order from Camera ID to sensor size group to `common`. [RAW tuning guide (Chinese)](./docs/photon-core-imaging-tuning.md)

## 🛠️ Technology Stack
* **UI**: Jetpack Compose
* **Camera API**: Camera2 API
* **Min SDK**: Android 11+ (minSdk 30)

## 🔨 Building

### NixOS / Nix (reproducible toolchain)

With flakes enabled, `flake.nix` provides a dev shell with JDK 21 and an Android SDK (platform 36, build-tools 35.0.0, NDK 29, CMake 3.22.1). Gradle comes from the project wrapper, no system Gradle needed:

```bash
nix develop
./gradlew assembleDefaultDebug      # debug APK
```

The debug APK installs alongside an existing Photon Camera installation (package `com.hinnka.mycamera.debug`).

> **Note:** the Gradle daemon requires JDK 21. The project's daemon JVM criteria originally pinned Amazon Corretto; this has been relaxed to any JDK 21, because Corretto auto-provisioning (foojay) fails to unpack on NixOS.

### Release builds (required for video performance)

Debug builds record video with noticeable stutter (camera-input starvation); release builds record smoothly at all frame rates. Use a release build whenever you are judging recording performance. To build a locally signed release APK:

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

A locally signed release uses the same package ID as official builds, so installing it replaces the existing app (uninstall first). To install a local release **alongside** the official Photon Camera instead, temporarily add an application ID suffix to the `release` build type in `app/build.gradle.kts`:

```kotlin
applicationIdSuffix = ".localtest"
```

Rebuild and install — it appears as a separate app (`com.hinnka.mycamera.localtest`) with its own settings. Remove the line when you are done testing.

## 🤝 Contribution & Feedback
Contributions of any kind are welcome! If you have questions or suggestions, please open an Issue.

## 📄 License
Except for third-party components, models, fonts, LUTs, and other assets that carry their own license notices in this repository, Photon Camera source code is licensed under the [Apache License 2.0](./LICENSE).

## Contact

Telegram: https://t.me/photoncameraapp
