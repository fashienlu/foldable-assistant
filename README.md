# Foldable Assistant / 折叠屏助手

Independent Android application for physical foldable-screen operation. This repository is separate from Watching Dot and contains no WD backend, virtual-display viewer, notification forwarding, network service, chat, file-transfer system, or general shell. The normal Android foreground notification for an explicitly started folding session is part of the existing application.

## Baseline and maintenance state

Version 2.4.47 (131) passed a same-signature upgrade and portrait and landscape UI checks on a private device. See the [change log](docs/CHANGELOG.md) for test scope.

- Package `com.bliss.headless.rustpreview`; verified installed baseline 2.4.39 (version code 123). 2.4.40 and 2.4.41 (code 125) were later local candidates, not confirmed installed. Version 2.4.42 (code 126), based on the maintained 2.4.41 source, was installed as a same-signature in-place upgrade on 2026-12-25 at 14:55 (UTC+08:00). Its frontend passed the explicitly authorized real-device checks. The later 2.4.46 (version code 130) was installed and frontend-checked on a private test device on 2026-12-26. Its primary tabs stay at the bottom; selected controls use Windows blue with white foreground and other surfaces remain grayscale. Physical folding, outer-screen touch, physical-screen-service behavior and frame rate remain unverified. No public APK release was made.
- React Native 0.89 / React 19.3 / TypeScript native UI, Android Java native module and Rust screen-policy core. Existing Shizuku interaction and screen permissions are retained; no WebView.
- This repository deliberately starts as a new history. Prior third-party credits remain in LICENSE and NOTICE. No APK, signing key, user/device settings, private network configurations, compiled Rust core, or local caches are committed.

## 现行规范（独立交付）

- [功能规范 FUNCTIONAL-REQUIREMENTS.md](docs/FUNCTIONAL-REQUIREMENTS.md)：独立功能合同，包含产品范围、系统能力及可测试的交付结果，不依赖前端设计。
- [前端设计规范 FRONTEND-DESIGN.md](docs/FRONTEND-DESIGN.md)：只规定视觉与交互形式，不增加或删减功能需求。

其他文件用于工程构建、历史基线和已发生的测试记录；不另设现行产品规范。安全、授权边界及真实验收继续有效。

## Build (Windows PowerShell)

1. Install JDK 17, Android SDK platform/build tools 37, Android NDK `28.2.13676358`, Node and pnpm. Install Rust and `rustup target add aarch64-linux-android`. Set `ANDROID_HOME` or `ANDROID_SDK_ROOT`, and optionally `ANDROID_NDK_HOME` to the chosen NDK. No device connection or signing credential is needed for build/tests.
2. Run `pnpm install --frozen-lockfile --ignore-scripts`. Then `pnpm exec tsc --noEmit` and `pnpm exec jest --runInBand --testTimeout 15000`.
3. Run `pwsh -File scripts/build-native-core.ps1`. It builds the Rust static library and JNI shared library from the source in `rust/`, producing the ignored `android/app/src/main/jniLibs/arm64-v8a/libflip_screen_core.so`.
4. `cd android; .\gradlew.bat :app:assembleRelease -PreactNativeArchitectures=arm64-v8a`. Output is an unsigned release candidate; use your own signing setup outside this repository only after acceptance. The debug variant has a separate application ID suffix `.screenrnqa` and must not be treated as a device upgrade.

Ordinary builds use official Gradle repositories and the locked JavaScript graph. A successful clean Ubuntu CI build used the exact NDK and SDK, compiled the Rust/JNI core and built and checked an unsigned arm64 release package. The workflow is manual-only and requires explicit confirmation of available free compute; it retains no artifact unless separately selected. Offline builds require the exact dependency cache. No embedded Metro server is needed for the assembled APK. Do not uninstall an installed version to bypass signature checks.

## Acceptance

No privileged fold/Shizuku action at startup; only explicit actions can start/stop the folding session. The 2.4.42 frontend was verified on an independent on-device display: system, light and dark appearance, quick navigation, scrolling, refresh and diagnostic-section presentation. Existing app data, authorization and grants were retained, and the app appearance was restored to system. Real physical folding, outer-screen touch, connection of the physical screen service and frame rate have not been measured; see docs/CHANGELOG.md for the exact acceptance scope.
