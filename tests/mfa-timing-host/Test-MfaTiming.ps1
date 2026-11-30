[CmdletBinding()]
param(
    [string]$Toolchain = (Join-Path $PSScriptRoot '../../.local/toolchain')
)

$ErrorActionPreference = 'Stop'
$project = (Resolve-Path (Join-Path $PSScriptRoot '../..')).Path
$java = Join-Path $Toolchain 'jdk-17.0.21.1+2/bin/java.exe'
$javac = Join-Path $Toolchain 'jdk-17.0.21.1+2/bin/javac.exe'
$main = Join-Path $project 'app/src/main/java/org/fingerprintphone/mvp'
$testSrc = Join-Path $PSScriptRoot 'src'
$output = Join-Path $env:TEMP ('mfa-timing-host-' + [guid]::NewGuid().ToString('N'))
$null = New-Item -Path $output -ItemType Directory -Force
try {
    $sources = @(
        (Get-ChildItem -LiteralPath $testSrc -Recurse -File -Filter '*.java' | ForEach-Object FullName)
        (Join-Path $main 'Ipv6FastReject.java')
        (Join-Path $main 'PersonalLeaseGuard.java')
        (Join-Path $main 'PersonalLoginTrafficCapture.java')
        (Join-Path $main 'PersonalNotificationState.java')
        (Join-Path $main 'VpnTrace.java')
    )
    & $javac --release 17 -encoding UTF-8 -proc:none -d $output @sources
    if ($LASTEXITCODE) { throw 'MFA timing / lease / IPv6 host test compile failed.' }
    foreach ($cls in @(
        'org.fingerprintphone.mvp.Ipv6FastRejectCheck',
        'org.fingerprintphone.mvp.PersonalLeaseGuardCheck',
        'org.fingerprintphone.mvp.PersonalLoginTrafficTimedCheck',
        'org.fingerprintphone.mvp.PersonalNotificationStateCheck'
    )) {
        & $java '-XX:-UsePerfData' -cp $output $cls
        if ($LASTEXITCODE) { throw "$cls failed." }
    }
} finally {
    Remove-Item -LiteralPath $output -Recurse -Force -ErrorAction SilentlyContinue
}
