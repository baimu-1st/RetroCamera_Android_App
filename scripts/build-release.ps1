<#
.SYNOPSIS
    构建 RetroCamera release 包，校验签名，复制到 dist/ 并生成 zip 与 SHA256 sidecar。

.EXAMPLE
    .\scripts\build-release.ps1
    构建并打包，不安装。

.EXAMPLE
    .\scripts\build-release.ps1 -Install
    构建、打包后用 adb 覆盖安装到已连接设备。

.EXAMPLE
    .\scripts\build-release.ps1 -ExpectedCertificate ''
    跳过证书指纹比对。
#>
[CmdletBinding()]
param(
    [switch]$Install,
    [ValidateSet('release', 'dev')]
    [string]$Variant = 'release',
    [string]$ExpectedCertificate = '3D82:5B12:13E5:1215:1643:722D:ECF5:7433:B85D:70A0:32B0:728C:2811:57AC:0832:43CB'
)

$ErrorActionPreference = 'Stop'
$projectRoot = Split-Path -Parent $PSScriptRoot
# Build artefacts live one level up, next to docs/ and dist/, so the repo root stays a plain
# set of top-level folders instead of a checkout mixed with its own outputs.
$repoRoot = Split-Path -Parent $projectRoot
Set-Location $projectRoot

function Write-Step([string]$message) { Write-Host "==> $message" -ForegroundColor Cyan }
function Write-Fail([string]$message) { Write-Host "ERROR: $message" -ForegroundColor Red; exit 1 }

# Native tools write progress to stderr, which PowerShell would otherwise turn
# into terminating errors under ErrorActionPreference=Stop.
function Invoke-Native {
    param([string]$FilePath, [string[]]$Arguments)
    $previous = $ErrorActionPreference
    $ErrorActionPreference = 'Continue'
    try {
        # Out-Host keeps the tool output visible without letting it become part of
        # this function's return value.
        & $FilePath @Arguments 2>&1 | Out-Host
        return $LASTEXITCODE
    } finally {
        $ErrorActionPreference = $previous
    }
}

# ---------------------------------------------------------------- toolchain
function Resolve-JavaHome {
    $candidates = New-Object System.Collections.Generic.List[string]
    $candidates.Add('E:\Environment\java\java17')
    if ($env:JAVA_HOME) { $candidates.Add($env:JAVA_HOME) }
    $candidates.Add('C:\Program Files\Android\Android Studio\jbr')

    foreach ($candidate in $candidates) {
        $java = Join-Path $candidate 'bin\java.exe'
        if (-not (Test-Path $java)) { continue }
        $previous = $ErrorActionPreference
        $ErrorActionPreference = 'Continue'
        $version = (& $java -version 2>&1 | Select-Object -First 1) -replace '.*version "([^"]+)".*', '$1'
        $ErrorActionPreference = $previous
        if ($version -match '^(1\.)?17\.') { return $candidate }
    }
    return $null
}

$javaHome = Resolve-JavaHome
if (-not $javaHome) { Write-Fail 'JDK 17 not found. Set JAVA_HOME to a JDK 17 installation.' }
$env:JAVA_HOME = $javaHome

$sdkDir = $null
$localProperties = Join-Path $projectRoot 'local.properties'
if (Test-Path $localProperties) {
    $line = Get-Content $localProperties | Where-Object { $_ -match '^\s*sdk\.dir=' } | Select-Object -First 1
    if ($line) { $sdkDir = ($line -replace '^\s*sdk\.dir\s*=\s*', '') -replace '\\\\', '\' }
}
if (-not $sdkDir) { $sdkDir = $env:ANDROID_HOME }
if (-not $sdkDir) { $sdkDir = $env:ANDROID_SDK_ROOT }
if (-not $sdkDir -or -not (Test-Path $sdkDir)) { Write-Fail 'Android SDK not found. Set sdk.dir in local.properties or ANDROID_HOME.' }

$buildTools = Get-ChildItem (Join-Path $sdkDir 'build-tools') -Directory -ErrorAction SilentlyContinue |
    Sort-Object { [version]($_.Name -replace '[^0-9.]', '') } -Descending | Select-Object -First 1
if (-not $buildTools) { Write-Fail "No build-tools found under $sdkDir." }
$apksigner = Join-Path $buildTools.FullName 'apksigner.bat'
$aapt = Join-Path $buildTools.FullName 'aapt.exe'

$adb = Join-Path $sdkDir 'platform-tools\adb.exe'
$isWindows = $env:OS -eq 'Windows_NT'
$gradlew = Join-Path $projectRoot $(if ($isWindows) { 'gradlew.bat' } else { 'gradlew' })

# ---------------------------------------------------------------- build
Write-Step "Building $Variant APK (JDK 17: $javaHome)"
$taskVariant = $Variant.Substring(0,1).ToUpper() + $Variant.Substring(1).ToLower()
$code = Invoke-Native -FilePath $gradlew -Arguments @(":app:assemble$taskVariant", '--no-daemon')
if ($code -ne 0) { Write-Fail "Gradle build failed with exit code $code." }

$apk = Join-Path $projectRoot "app\build\outputs\apk\$Variant\app-$Variant.apk"
if (-not (Test-Path $apk)) {
    $unsigned = Join-Path $projectRoot "app\build\outputs\apk\$Variant\app-$Variant-unsigned.apk"
    if (Test-Path $unsigned) {
        Write-Fail "Gradle produced an unsigned APK ($unsigned). Check that the '$Variant' build type sets signingConfig."
    }
    Write-Fail "APK not found at $apk"
}

# ---------------------------------------------------------------- signing
Write-Step 'Verifying signing certificate'
$previousPreference = $ErrorActionPreference
$ErrorActionPreference = 'Continue'
$certOutput = & $apksigner verify --print-certs $apk 2>&1
$ErrorActionPreference = $previousPreference
$certLine = ($certOutput | Select-String 'SHA-256 digest:').Line
if (-not $certLine) { Write-Fail 'Could not read the signing certificate from the APK.' }
$actual = ($certLine -replace '.*SHA-256 digest:\s*', '').Trim()
Write-Host "    certificate: $actual"

if ($ExpectedCertificate) {
    $expected = $ExpectedCertificate -replace '[^0-9A-Fa-f]', ''
    $normalized = $actual -replace '[^0-9A-Fa-f]', ''
    if ($normalized -ne $expected) {
        Write-Fail ("Certificate mismatch.`n  expected: $expected`n  actual  : $normalized`n" +
                'The APK cannot upgrade an installation signed with a different key.')
    }
    Write-Host "    matches the expected project certificate"
}

# ---------------------------------------------------------------- package
$versionName = 'unknown'
$badging = & $aapt dump badging $apk 2>$null
$versionMatch = ($badging | Select-String "versionName='([^']+)'").Matches
if ($versionMatch.Count -gt 0) { $versionName = $versionMatch[0].Groups[1].Value }

$distDir = Join-Path $repoRoot 'dist'
New-Item -ItemType Directory -Force -Path $distDir | Out-Null
# The dev build type already appends "-dev" to versionName; do not repeat it in the file name.
$baseName = if ($versionName.EndsWith("-$Variant")) { "RetroCamera-v$versionName" }
            else { "RetroCamera-v$versionName-$Variant" }
$distApk = Join-Path $distDir "$baseName.apk"
$distZip = Join-Path $distDir "$baseName.zip"

Copy-Item $apk $distApk -Force

function Write-Sidecar([string]$file) {
    $hash = (Get-FileHash $file -Algorithm SHA256).Hash.ToLower()
    $line = "$hash *$([System.IO.Path]::GetFileName($file))"
    Set-Content -Path "$file.sha256" -Value $line -Encoding ascii -NoNewline
    Write-Host ("    {0}  {1}  ({2:N0} bytes)" -f $hash.Substring(0, 16), [System.IO.Path]::GetFileName($file), (Get-Item $file).Length)
}

Write-Sidecar $distApk

# The host may enforce fail-closed deletion hooks, so only touch files that exist.
if (Test-Path $distZip) { Remove-Item $distZip -Force }
Compress-Archive -Path $distApk, "$distApk.sha256" -DestinationPath $distZip
Write-Sidecar $distZip

# ---------------------------------------------------------------- install
if ($Install) {
    if (-not (Test-Path $adb)) { Write-Fail "adb not found at $adb" }
    Invoke-Native -FilePath $adb -Arguments @('start-server') | Out-Null
    # adb prints CRLF on Windows, so anchor the state match loosely.
    $devices = (& $adb devices) | Select-String '\sdevice\s*$'
    if (-not $devices) { Write-Fail 'No authorized adb device found.' }
    Write-Step "Installing $distApk"
    $code = Invoke-Native -FilePath $adb -Arguments @('install', '-r', $distApk)
    if ($code -ne 0) {
        # HyperOS rejects streamed installs with INSTALL_FAILED_USER_RESTRICTED even when
        # "install over USB" is enabled. Pushing the APK and installing it locally takes a
        # different path through the package manager and is not blocked the same way.
        Write-Host '    streamed install refused, retrying from device storage'
        $remote = '/data/local/tmp/rc-install.apk'
        Invoke-Native -FilePath $adb -Arguments @('push', $distApk, $remote) | Out-Null
        $code = Invoke-Native -FilePath $adb -Arguments @('shell', 'pm', 'install', '-r', $remote)
        Invoke-Native -FilePath $adb -Arguments @('shell', 'rm', '-f', $remote) | Out-Null
    }
    if ($code -ne 0) { Write-Fail "adb install failed with exit code $code." }
}

Write-Step 'Done'
Write-Host "    APK: $distApk"
Write-Host "    ZIP: $distZip"
