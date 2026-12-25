param([string]$NdkRoot = $env:ANDROID_NDK_HOME)
$ErrorActionPreference = 'Stop'
$Root = Split-Path -Parent $PSScriptRoot
if (!$NdkRoot) {
  $sdk = if ($env:ANDROID_HOME) { $env:ANDROID_HOME } else { $env:ANDROID_SDK_ROOT }
  if (!$sdk) { throw 'Set ANDROID_HOME or ANDROID_NDK_HOME' }
  $NdkRoot = Join-Path $sdk 'ndk\28.2.13676358'
}
$bin = Join-Path $NdkRoot 'toolchains\llvm\prebuilt\windows-x86_64\bin'
$clang = Join-Path $bin 'aarch64-linux-android29-clang.cmd'
if (!(Test-Path -LiteralPath $clang)) { throw 'Android NDK clang unavailable' }
$env:CARGO_TARGET_AARCH64_LINUX_ANDROID_LINKER = $clang
Push-Location (Join-Path $Root 'rust')
try {
  & cargo build --locked --release --target aarch64-linux-android
  if ($LASTEXITCODE) { throw 'Rust core build failed' }
  $lib = Join-Path (Get-Location) 'target\aarch64-linux-android\release\libflip_screen_core.a'
  $out = Join-Path $Root 'android\app\src\main\jniLibs\arm64-v8a'
  New-Item -ItemType Directory -Path $out -Force | Out-Null
  & $clang -fPIC -shared -Wl,-z,max-page-size=16384 -Wl,-z,defs screen_jni.c $lib -llog -ldl -lm -o (Join-Path $out 'libflip_screen_core.so')
  if ($LASTEXITCODE) { throw 'JNI link failed' }
} finally { Pop-Location }
