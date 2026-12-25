# Foldable Assistant / 折叠屏助手

Independent Android application for physical foldable-screen operation. This repository is separate from Watching Dot and contains no WD backend, virtual-display viewer, notification forwarding, network service, chat, file-transfer system, or general shell. The normal Android foreground notification for an explicitly started folding session is part of the existing application.

## Baseline and maintenance state

- Package `com.bliss.headless.rustpreview`; verified installed baseline 2.4.39 (version code 123). 2.4.40 and 2.4.41 (code 125) were later local candidates, not confirmed installed. This source candidate is 2.4.42 (code 126), based on the maintained 2.4.41 source. It is not installed or released.
- React Native 0.89 / React 19.3 / TypeScript native UI, Android Java native module and Rust screen-policy core. Existing Shizuku interaction and screen permissions are retained; no WebView.
- This repository deliberately starts as a new history. Prior third-party credits remain in LICENSE and NOTICE. No APK, signing key, user/device settings, private network configurations, compiled Rust core, or local caches are committed.

## Build (Windows PowerShell)

1. Install JDK 17, Android SDK platform/build tools 37, Android NDK `28.2.13676358`, Node and pnpm. Install Rust and `rustup target add aarch64-linux-android`. Set `ANDROID_HOME` or `ANDROID_SDK_ROOT`, and optionally `ANDROID_NDK_HOME` to the chosen NDK. No device connection or signing credential is needed for build/tests.
2. Run `pnpm install --frozen-lockfile --ignore-scripts`. Then `pnpm exec tsc --noEmit` and `pnpm exec jest --runInBand --testTimeout 15000`.
3. Run `pwsh -File scripts/build-native-core.ps1`. It builds the Rust static library and JNI shared library from the source in `rust/`, producing the ignored `android/app/src/main/jniLibs/arm64-v8a/libflip_screen_core.so`.
4. `cd android; .\gradlew.bat :app:assembleRelease -PreactNativeArchitectures=arm64-v8a`. Output is an unsigned release candidate; use your own signing setup outside this repository only after acceptance. The debug variant has a separate application ID suffix `.screenrnqa` and must not be treated as a device upgrade.

Ordinary builds use official Gradle repositories and the locked JavaScript graph. Offline builds require the exact dependency cache. No embedded Metro server is needed for the assembled APK. Do not uninstall an installed version to bypass signature checks.

## Acceptance

No privileged fold/shizuku action at startup; only explicit actions can start/stop the folding session. Verify screen topology, fold-state selection/reset, app fullscreen allowlist, selectable touch device selection, rotation/mirror options, start/stop touch relay and diagnostics on a test/device after explicit authorization. Unit tests use synthetic data and do not verify actual hardware posture or touch behavior.
