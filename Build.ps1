[CmdletBinding()]
param(
    [string]$JavaHome,
    [string]$SdkRoot,
    [string]$GradleBin,
    [Parameter(Mandatory)] [string]$DebugKeystore,
    [switch]$Offline,
    [switch]$SkipLint
)

$ErrorActionPreference = 'Stop'
$project = $PSScriptRoot
$existingKey = (Get-Item -LiteralPath $DebugKeystore).FullName
$local = Join-Path $project '.local'
$toolchain = Join-Path $local 'toolchain'

if (-not $JavaHome) {
    $bundledJava = Get-ChildItem -LiteralPath $toolchain -Directory -ErrorAction SilentlyContinue |
        Where-Object { Test-Path -LiteralPath (Join-Path $_.FullName 'bin\javac.exe') } |
        Select-Object -First 1
    $JavaHome = if ($bundledJava) { $bundledJava.FullName } else { $env:JAVA_HOME }
}
if (-not $SdkRoot) {
    $bundledSdk = Join-Path $toolchain 'android-sdk'
    $SdkRoot = if (Test-Path -LiteralPath $bundledSdk) { $bundledSdk } elseif ($env:ANDROID_HOME) {
        $env:ANDROID_HOME
    } else { $env:ANDROID_SDK_ROOT }
}
if (-not $GradleBin) {
    $bundledGradle = Join-Path $toolchain 'gradle-8.11.1\bin\gradle.bat'
    $GradleBin = if (Test-Path -LiteralPath $bundledGradle) { $bundledGradle } else {
        (Get-Command gradle.bat -ErrorAction SilentlyContinue).Source
    }
}

if (-not $JavaHome -or -not (Test-Path -LiteralPath (Join-Path $JavaHome 'bin\javac.exe'))) {
    throw 'Pass -JavaHome pointing at a full JDK 17.'
}
if (-not $SdkRoot -or -not (Test-Path -LiteralPath (Join-Path $SdkRoot 'platforms\android-35\android.jar'))) {
    throw 'Pass -SdkRoot with Android SDK platform 35 and build-tools 35.0.0.'
}
if (-not (Test-Path -LiteralPath (Join-Path $SdkRoot 'build-tools\35.0.0\aapt2.exe'))) {
    throw 'Install Android SDK build-tools 35.0.0 in the selected SDK.'
}
if (-not $GradleBin -or -not (Test-Path -LiteralPath $GradleBin)) {
    throw 'Pass -GradleBin pointing at Gradle 8.11.1 bin\gradle.bat.'
}

$vars = 'JAVA_HOME','ANDROID_HOME','ANDROID_SDK_ROOT','GRADLE_USER_HOME','ANDROID_USER_HOME'
$prior = @{}
foreach ($var in $vars) { $prior[$var] = [Environment]::GetEnvironmentVariable($var, 'Process') }
Push-Location $project
try {
    $env:JAVA_HOME = $JavaHome
    $env:ANDROID_HOME = $SdkRoot
    $env:ANDROID_SDK_ROOT = $SdkRoot
    $env:GRADLE_USER_HOME = Join-Path $local 'gradle-cache'
    $env:ANDROID_USER_HOME = Join-Path $local 'android-build'
    New-Item -Path $env:ANDROID_USER_HOME -ItemType Directory -Force | Out-Null
    $expectedSigner = '7a82f9293e598d2d3179dcd20c48b812e8725112e8f0fae10cc650e35dd574eb'
    $certificate = & (Join-Path $JavaHome 'bin\keytool.exe') -list -rfc -keystore $existingKey -storepass android -alias androiddebugkey
    if ($LASTEXITCODE) { throw 'Could not read the public certificate from the supplied keystore.' }
    $pem = [regex]::Match(($certificate -join [Environment]::NewLine),
        '-----BEGIN CERTIFICATE-----\s*([A-Za-z0-9+/=\s]+)-----END CERTIFICATE-----')
    if (-not $pem.Success) { throw 'No public certificate found in the supplied keystore.' }
    $sha = [Security.Cryptography.SHA256]::Create()
    try {
        $current = [BitConverter]::ToString($sha.ComputeHash(
            [Convert]::FromBase64String($pem.Groups[1].Value))).Replace('-', '')
    } finally {
        $sha.Dispose()
    }
    if ($current -ine $expectedSigner) { throw 'The supplied keystore does not match the original APK certificate.' }

    $tasks = @('assembleDebug')
    if (-not $SkipLint) { $tasks += 'lintDebug' }
    $options = @('--no-daemon', '--console=plain', "-PlocalDebugKeystore=$existingKey")
    if ($Offline) { $options += '--offline' }
    & $GradleBin @options @tasks
    if ($LASTEXITCODE) { throw "Gradle exited with code $LASTEXITCODE." }
    $apk = Join-Path $project 'app\build\outputs\apk\debug\app-debug.apk'
    $signed = & (Join-Path $SdkRoot 'build-tools\35.0.0\apksigner.bat') verify --print-certs $apk
    if ($LASTEXITCODE -ne 0 -or $signed -notcontains "Signer #1 certificate SHA-256 digest: $expectedSigner") {
        throw 'The assembled APK did not retain the original certificate.'
    }
    Get-FileHash -Algorithm SHA256 -LiteralPath $apk
} finally {
    Pop-Location
    foreach ($var in $vars) { [Environment]::SetEnvironmentVariable($var, $prior[$var], 'Process') }
}
