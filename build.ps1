# Builds the LSPosed module APK on Windows (PowerShell 5.1+ / PowerShell 7).
# Requires: JDK 17+, Android SDK (build-tools + platform).
# NOT TESTED on Windows: written on Linux, where PowerShell is not available.
# If something fails, send the error output.
$ErrorActionPreference = 'Stop'

Set-Location $PSScriptRoot

$Out = 'COS17_VolumeAnim.apk'

function Get-SdkDir {
    if ($env:ANDROID_SDK_ROOT -and (Test-Path $env:ANDROID_SDK_ROOT)) { return $env:ANDROID_SDK_ROOT }
    if ($env:ANDROID_HOME -and (Test-Path $env:ANDROID_HOME)) { return $env:ANDROID_HOME }
    $default = Join-Path $env:LOCALAPPDATA 'Android\Sdk'
    if (Test-Path $default) { return $default }
    throw 'Android SDK not found. Set ANDROID_SDK_ROOT or ANDROID_HOME.'
}

function Invoke-Tool {
    param(
        [Parameter(Mandatory = $true)][string]$Exe,
        [Parameter(ValueFromRemainingArguments = $true)][string[]]$Arguments
    )
    & $Exe @Arguments
    if ($LASTEXITCODE -ne 0) {
        throw "$Exe failed with exit code $LASTEXITCODE"
    }
}

$sdk = Get-SdkDir

$buildTools = Get-ChildItem (Join-Path $sdk 'build-tools') -Directory |
    Where-Object { Test-Path (Join-Path $_.FullName 'aapt2.exe') } |
    Sort-Object @{ Expression = { try { [version](($_.Name -split '-')[0]) } catch { [version]'0.0' } } } -Descending |
    Select-Object -First 1
if (-not $buildTools) { throw "No build-tools with aapt2.exe under $sdk\build-tools" }

$platform = Get-ChildItem (Join-Path $sdk 'platforms') -Directory |
    Where-Object { Test-Path (Join-Path $_.FullName 'android.jar') } |
    Sort-Object @{ Expression = { try { [version]($_.Name -replace '^android-', '') } catch { [version]'0.0' } } } -Descending |
    Select-Object -First 1
if (-not $platform) { throw "No platform with android.jar under $sdk\platforms" }

$PlatformJar = Join-Path $platform.FullName 'android.jar'
$aapt2 = Join-Path $buildTools.FullName 'aapt2.exe'
$d8 = Join-Path $buildTools.FullName 'd8.bat'
$zipalign = Join-Path $buildTools.FullName 'zipalign.exe'
$apksigner = Join-Path $buildTools.FullName 'apksigner.bat'

foreach ($tool in @($aapt2, $d8, $zipalign, $apksigner)) {
    if (-not (Test-Path $tool)) { throw "Missing $tool" }
}
foreach ($cmd in @('javac', 'keytool')) {
    if (-not (Get-Command $cmd -ErrorAction SilentlyContinue)) { throw "$cmd not found in PATH (install JDK 17+)" }
}

Write-Host "SDK:          $sdk"
Write-Host "Build-tools:  $($buildTools.Name)"
Write-Host "Platform:     $($platform.Name)"

Remove-Item build -Recurse -Force -ErrorAction SilentlyContinue
New-Item -ItemType Directory -Force build\res, build\classes, build\dex | Out-Null

Invoke-Tool $aapt2 compile --dir res -o build\res\compiled.zip

Invoke-Tool $aapt2 link `
    -o build\base.apk `
    -I $PlatformJar `
    --manifest AndroidManifest.xml `
    --min-sdk-version 28 `
    --target-sdk-version 37 `
    build\res\compiled.zip

$sources = @(Get-ChildItem -Path stubs, src -Recurse -Filter *.java | ForEach-Object { $_.FullName })
Invoke-Tool javac --release 17 -encoding UTF-8 -cp $PlatformJar -d build\classes $sources

$classes = @(Get-ChildItem build\classes\dev -Recurse -Filter *.class | ForEach-Object { $_.FullName })
Invoke-Tool $d8 --lib $PlatformJar --min-api 28 --output build\dex $classes

Copy-Item build\base.apk build\unsigned.apk
Add-Type -AssemblyName System.IO.Compression.FileSystem
$zipPath = (Resolve-Path build\unsigned.apk).Path
$zip = [System.IO.Compression.ZipFile]::Open($zipPath, 'Update')
try {
    [System.IO.Compression.ZipFileExtensions]::CreateEntryFromFile(
        $zip, (Resolve-Path build\dex\classes.dex).Path, 'classes.dex',
        [System.IO.Compression.CompressionLevel]::Optimal) | Out-Null
    [System.IO.Compression.ZipFileExtensions]::CreateEntryFromFile(
        $zip, (Resolve-Path assets\xposed_init).Path, 'assets/xposed_init',
        [System.IO.Compression.CompressionLevel]::Optimal) | Out-Null
}
finally {
    $zip.Dispose()
}

$keystore = Join-Path $env:USERPROFILE '.android\debug.keystore'
if (-not (Test-Path $keystore)) {
    New-Item -ItemType Directory -Force (Split-Path $keystore) | Out-Null
    Invoke-Tool keytool -genkeypair -keystore $keystore -storepass android -keypass android `
        -alias androiddebugkey -keyalg RSA -keysize 2048 -validity 10000 `
        -dname 'CN=Android Debug,O=Android,C=US'
}

Invoke-Tool $zipalign -f -p 4 build\unsigned.apk build\aligned.apk
Invoke-Tool $apksigner sign --ks $keystore --ks-pass pass:android --key-pass pass:android --out $Out build\aligned.apk

Write-Host "Built: $(Join-Path $PWD $Out)"
