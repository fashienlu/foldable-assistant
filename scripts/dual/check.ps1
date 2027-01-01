# Run from the candidate root. Never connects to Android or links the grab-capable helper.
$ErrorActionPreference = 'Stop'
$PSNativeCommandUseErrorActionPreference = $true
if ($PSVersionTable.PSVersion -lt [version]'7.3') { throw 'Use PowerShell 7.3+' }
$sdk = (Get-Content android/local.properties | Select-String '^sdk.dir=').Line.Substring(8)
$bin = "$sdk/ndk/28.2.13676358/toolchains/llvm/prebuilt/windows-x86_64/bin"
$clang = "$bin/clang.exe"
New-Item -ItemType Directory -Force qa-local | Out-Null
$flags = @('-O2','-Wall','-Wextra','-Werror')
& $clang @flags --target=x86_64-pc-windows-msvc -ffreestanding -c scripts/dual/test.c -o qa-local/test.obj
& "$bin/ld.lld.exe" -flavor link /entry:main /subsystem:console /nodefaultlib /out:qa-local/test.exe qa-local/test.obj
& ./qa-local/test.exe
Write-Output 'PASS native protocol and lease tests'
$flags += @('--target=aarch64-linux-android29','-D_GNU_SOURCE')
& $clang @flags -DCONTROLLED_WINDOW -c scripts/dual/transport.c -o qa-local/transport.o
& $clang @flags -Wno-unused-function '-Wl,-z,max-page-size=16384' scripts/dual/transport.c -o qa-local/register-only
javac -cp "$sdk/platforms/android-37.0/android.jar" -d qa-local scripts/dual/DiagnosticWindow.java
javac -d qa-local android/app/src/main/java/com/bliss/headless/DualTouchStream.java scripts/tests/DualTouchStreamTest.java
java -cp qa-local com.bliss.headless.DualTouchStreamTest
javac -encoding UTF-8 -cp qa-local -d qa-local android/app/src/main/java/com/bliss/headless/DiagnosticOwner.java android/app/src/main/java/com/bliss/headless/ControlFixture.java scripts/tests/DiagnosticOwnerTest.java
java -cp qa-local com.bliss.headless.DiagnosticOwnerTest
javac -encoding UTF-8 -cp qa-local -d qa-local android/app/src/main/java/com/bliss/headless/TrialControls.java scripts/tests/TrialControlsTest.java
java -cp qa-local com.bliss.headless.TrialControlsTest
javac -encoding UTF-8 -cp qa-local -d qa-local android/app/src/main/java/com/bliss/headless/IndicatorGate.java scripts/tests/CalibrationTest.java
java -cp qa-local com.bliss.headless.CalibrationTest
Get-FileHash qa-local/register-only
