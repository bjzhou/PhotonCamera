{
  description = "PhotonCamera — reproducible build environment for the Android camera app";

  # The project tracks a bleeding-edge Android toolchain (compileSdk 36,
  # AGP 8.13, Kotlin 2.3, NDK 29), so pin nixpkgs to a recent branch that
  # still carries those SDK/NDK packages.
  inputs.nixpkgs.url = "github:NixOS/nixpkgs/nixos-unstable";

  outputs = { self, nixpkgs }:
    let
      systems = [ "x86_64-linux" "aarch64-linux" ];
      forAllSystems = f: nixpkgs.lib.genAttrs systems f;

      # Versions mirrored from app/build.gradle.kts:
      #   compileSdk = 36
      #   ndkVersion = "29.0.14206865"
      #   externalNativeBuild.cmake.version = "3.22.1"
      #   ndk.abiFilters = [ "arm64-v8a" ]
      # If `nix develop` fails to evaluate because your nixpkgs snapshot does
      # not carry one of these exact versions, query what is available and
      # adjust the values below.
      compileSdkVersion = "36";
      # The project does not pin buildToolsVersion, so AGP 8.13 uses its default
      # (35.0.0). It must be present in the read-only Nix SDK or AGP tries (and
      # fails) to download it.
      buildToolsVersion = "35.0.0";
      ndkVersion = "29.0.14206865";
      cmakeVersion = "3.22.1";
    in
    {
      devShells = forAllSystems (system:
        let
          pkgs = import nixpkgs {
            inherit system;
            config = {
              allowUnfree = true;                 # the Android SDK is proprietary
              android_sdk.accept_license = true;  # pre-accept the SDK licenses
            };
          };

          androidSdk =
            (pkgs.androidenv.composeAndroidPackages {
              platformVersions = [ compileSdkVersion ];
              buildToolsVersions = [ buildToolsVersion ];
              abiVersions = [ "arm64-v8a" ];
              includeNDK = true;
              ndkVersions = [ ndkVersion ];
              cmakeVersions = [ cmakeVersion ];
            }).androidsdk;

          sdkRoot = "${androidSdk}/libexec/android-sdk";
        in
        {
          default = pkgs.mkShell {
            packages = with pkgs; [
              # The Gradle daemon is pinned to JDK 21 by gradle/gradle-daemon-jvm.properties,
              # so provide JDK 21 (nixpkgs' jdk setup-hook exports JAVA_HOME for it).
              # The app itself compiles to Java 17 bytecode (source/target/jvmTarget = 17),
              # which JDK 21 handles fine. Use `temurin-bin-21` instead if jdk21 is
              # unavailable in your nixpkgs snapshot.
              jdk21
              androidSdk  # platforms;android-36, build-tools, NDK, CMake, platform-tools
              git
              unzip
            ];

            shellHook = ''
              export ANDROID_HOME="${sdkRoot}"
              export ANDROID_SDK_ROOT="${sdkRoot}"
              # NixOS fix: make Gradle use the Nix-built aapt2 instead of the
              # one fetched from Maven (the Maven binary misbehaves under Nix).
              export GRADLE_OPTS="-Dorg.gradle.project.android.aapt2FromMavenOverride=${sdkRoot}/build-tools/${buildToolsVersion}/aapt2"

              echo "PhotonCamera Android dev shell"
              echo "  JAVA_HOME    : ''${JAVA_HOME:-unset (java on PATH)}"
              echo "  ANDROID_HOME : $ANDROID_HOME"
              echo
              echo "  ./gradlew assembleDefaultDebug       # build the debug APK"
              echo "  ./gradlew compileDefaultDebugKotlin  # Kotlin compile check"
              echo "  ./gradlew buildCMakeDebug            # native (CMake/NDK) check"
            '';
          };
        });
    };
}