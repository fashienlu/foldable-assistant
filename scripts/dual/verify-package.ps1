param(
    [Parameter(Mandatory)][ValidateSet("controlled","rehearsal")][string]$Mode,
    [string]$Apk = "android/app/build/outputs/apk/release/app-release-unsigned.apk"
)
$ErrorActionPreference='Stop'
$sdk=(Get-Content android/local.properties | Select-String '^sdk.dir=').Line.Substring(8)
$digest=Get-Content "android/app/build/generated/$Mode/java/com/bliss/headless/RehearsalDigest.java" -Raw
$zip=[IO.Compression.ZipFile]::OpenRead((Resolve-Path $Apk).Path)
try {
    foreach ($name in @("rehearsal","window")) {
        $entry=$zip.GetEntry("lib/arm64-v8a/libfold_$name.so")
        if ($Mode -eq 'rehearsal' -and $name -eq 'window') {
            if ($entry -or !$digest.Contains('LIVE = ""')) { throw "Unexpected live capability" }
            continue
        }
        if (!$entry) { throw "Missing $name" }
        $stream=$entry.Open()
        $memory=[IO.MemoryStream]::new()
        try { $stream.CopyTo($memory); $bytes=$memory.ToArray() }
        finally { $stream.Dispose(); $memory.Dispose() }
        $hash=[Convert]::ToHexString([Security.Cryptography.SHA256]::HashData($bytes)).ToLowerInvariant()
        $field=if ($name -eq 'window') {'LIVE'} else {'SHA'}
        if (!$digest.Contains($field+' = "'+$hash+'"')) { throw "Digest mismatch" }
        $strings=[Text.Encoding]::ASCII.GetString($bytes)
        if ($name -eq 'window') {
            foreach ($key in @('--supervised','gpio-keys','/dev/input/event7','/dev/input/event8')) {
                if (!$strings.Contains($key)) { throw "Missing $key" }
            }
        } elseif ($strings -match '/dev/input|--supervised' -or $strings -notmatch '--rehearse') {
            throw 'Rehearsal capability mismatch'
        }
        "$name $hash"
    }
} finally { $zip.Dispose() }
$meta=& "$sdk/build-tools/37.0.0/aapt.exe" dump badging $Apk
if ($LASTEXITCODE -or $meta[0] -notmatch "name='com.bliss.headless.rustpreview' versionCode='134'" -or
    !($meta -match "^native-code: 'arm64-v8a'$")) { throw 'Package mismatch' }
$meta[0]
(Get-FileHash $Apk).Hash
