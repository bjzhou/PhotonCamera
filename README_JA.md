# Photon Camera

[English](./README_EN.md) | [简体中文](./README_CN.md) | [日本語](./README_JA.md)

[![Google Play](https://img.shields.io/badge/Google%20Play-Get%20it%20on-green?logo=google-play&logoColor=white)](https://play.google.com/store/apps/details?id=com.hinnka.mycamera)

Photon Camera は、静止画撮影に重点を置いたオープンソースの Android カメラアプリです。
現代のミラーレスカメラに近い操作感と画質を再現することを目指しています。

## 🌟 主な機能

### 1. 高度な LUT 対応

* **複数フォーマットに対応**：`.cube`、`.png`（Halfs / Fulls）、`.xmp` プロファイルの読み込みと適用に対応しています。
* **リアルタイムプレビュー**：高性能シェーダーにより、LUT をリアルタイムで適用し、「見たまま撮れる」WYSIWYG プレビューを実現します。
* **カスタムインポート**：独自の LUT ライブラリを簡単に読み込み、自分だけの色表現を作成できます。

### 2. 高度なカラーレシピ

複数のパラメータを細かく調整できる、プロ向けのカラー調整システムです。

* **基本調整**：露出、コントラスト、ハイライト、シャドウ、彩度、色温度、色かぶり補正。
* **表現系エフェクト**：カラーエフェクト、ビネット、グレイン、フェード、銀残し。
* **プロ向けフィルター**：**HDF**（Highlight Diffusion Filter）、色収差表現、ノイズ、低解像度表現。

### 3. モーションフォト

* **独自のマルチベンダー対応**：Android の Motion Photo において、Xiaomi、Samsung、Pixel など複数メーカーへ対応するオープンソース実装を提供しています。
* **動きのある瞬間を記録**：静止画と同時に短い動画クリップを撮影できます。

### 4. 高速連写

* **フレーム数無制限**：撮影枚数に上限のない高速連写モードを搭載しています。
* **LUT 対応**：連写中でも LUT フィルターをリアルタイムで適用できます。

### 5. マルチフレーム合成 ＆ 超解像

* **画質向上**：高度なマルチフレームスタッキングにより画質を向上させます。
* **ノイズ低減**：自然なディテールを保ちながら、効果的にノイズを低減します。

### 6. 大口径ボケ表現

* **AI ベース**：ローカルで動作する **Depth Anything V2** 深度推定モデルを使用します。
* **高精度な深度推定**：被写体と背景の距離を高精度に推定し、自然なボケの遷移を実現します（継続的に改善中）。
* **オンデマンドダウンロード**：モデルは APK には同梱されません。仮想絞りを初めて有効にした際に、検証済みモデルのダウンロードが案内されます。

### 7. Phantom Mode

* **RAW 品質**：Photon Camera の LUT エンジンを適用しながら、システムカメラと直接連携して撮影します。
  一般的なサードパーティ製カメラ API で起こりやすい「画質劣化」や「過度なシャープネス」を回避します。

### 8. AI カラーシミュレーション

* **スマートスタイライズ**：**Google Nano Banana 2** 技術を利用して参照画像を解析し、元の色を復元したうえでカラープロファイルを抽出し、カスタム LUT を生成します。

## RAW チューニング

RAW の設定ファイルを使うと、プロモードと超高解像度モードの撮影フレーム数、RAW 測光、ノイズキャリブレーション、マルチフレーム合成、ノイズ低減、シャープネス、超解像を調整できます。どちらのテンプレートにもアプリの既定値が入っており、各パラメーターの用途と設定範囲がコメントに記載されています。[英語テンプレート](./docs/examples/raw-tuning-template.en.jsonc) · [簡体字中国語テンプレート](./docs/examples/raw-tuning-template.zh-CN.jsonc)

いずれかのテンプレートをダウンロードして編集し、UTF-8 の `.jsonc` ファイルとして保存します。アプリで **設定 → プロモード設定 → Configuration File → Import (.jsonc)** を開いてファイルを選ぶと、読み込んだ設定が自動的に適用されます。

共通の値は `common` に指定し、センサーサイズのグループや Camera ID ごとに変更したい項目は `lenses` で上書きします。各項目は Camera ID、センサーサイズのグループ、`common` の順に参照されます。[RAW チューニングガイド（中国語）](./docs/photon-core-imaging-tuning.md)

## 🛠️ 技術スタック

* **UI**：Jetpack Compose
* **Camera API**：Camera2 API
* **最小 SDK**：Android 11 以降（minSdk 30）

## 🔨 ビルド

### NixOS / Nix（再現可能なツールチェーン）

Flakes を有効にして `flake.nix` を使うと、JDK 21 と Android SDK（platform 36、build-tools 35.0.0、NDK 29、CMake 3.22.1）入りの開発シェルが使えます。Gradle はプロジェクトの wrapper で提供されるため、システム全体へのインストールは不要です：

```bash
nix develop
./gradlew assembleDefaultDebug      # debug APK
```

debug APK は既存の Photon Camera と並行インストールできます（パッケージ名 `com.hinnka.mycamera.debug`）。

> **注：** Gradle daemonには JDK 21 が必要です。プロジェクトの daemon JVM 条件は元々 Amazon Corretto に固定されていましたが、Corretto の自動プロビジョニング（foojay）が NixOS で展開に失敗するため、任意の JDK 21 を受け入れるよう緩和しました。

### Release ビルド（動画性能に必須）

debug ビルドは録画時に顕著なカクつき（カメラ入力のフレーム不足）ありますが、release ビルドは全フレームレートでスムーズです。録画性能を判断する際は必ず release ビルドを使ってください。ローカル署名の release APK のビルド方法：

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

ローカル署名の release は公式ビルドと同じパッケージ ID を使用するため、インストールすると既存のアプリを置き換えます（先にアンインストールしてください）。公式の Photon Camera と**並行インストール**するには、一時的に `app/build.gradle.kts` の `release` build type に application ID サフィックスを追加してください：

```kotlin
applicationIdSuffix = ".localtest"
```

再ビルドしてインストールすると、別のアプリ（`com.hinnka.mycamera.localtest`、独自の設定）として表示されます。テストが終わったらその行を削除してください。

## 🤝 コントリビューション・フィードバック

あらゆる種類のコントリビューションを歓迎します。
質問や提案がある場合は、Issue を作成してください。

## 📄 ライセンス

本リポジトリ内で個別のライセンス表記が付与されているサードパーティ製コンポーネント、モデル、フォント、LUT、その他のアセットを除き、Photon Camera のソースコードは [Apache License 2.0](./LICENSE) のもとで提供されています。

## 連絡先

Telegram: https://t.me/photoncameraapp