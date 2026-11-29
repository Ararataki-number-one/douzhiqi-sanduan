[CmdletBinding()]
param(
    [string]$Toolchain = (Join-Path $PSScriptRoot '../../.local/toolchain')
)

$ErrorActionPreference = 'Stop'
$project = (Resolve-Path (Join-Path $PSScriptRoot '../..')).Path
$java = Join-Path $Toolchain 'jdk-17.0.21.1+2/bin/java.exe'
$javac = Join-Path $Toolchain 'jdk-17.0.21.1+2/bin/javac.exe'
$sdk = Join-Path $Toolchain 'android-sdk/platforms/android-35/android.jar'
$source = Join-Path $project 'app/src/main/java/org/fingerprintphone/mvp/EntryIpv4Resolver.java'
$package = Split-Path -Parent $source
$test = Join-Path $PSScriptRoot 'EntryIpv4ResolverTest.java'
$qa = Join-Path $project '.local/runtime-qa'
$output = Join-Path $qa 'entry-ipv4-dev30-host'
$null = New-Item -Path $output -ItemType Directory -Force
& $javac --release 17 -encoding UTF-8 -proc:none -cp $sdk -d $output $source $test
if ($LASTEXITCODE) { throw 'Entry IPv4 resolver compile failed.' }
& $java '-XX:-UsePerfData' -cp "$output;$sdk" org.fingerprintphone.mvp.EntryIpv4ResolverTest

if ($LASTEXITCODE) { throw 'Entry IPv4 resolver test failed.' }
$snake = Join-Path $project '.local/clash-engine/snakeyaml-2.5.jar'
$wireguard = Join-Path $qa 'wireguard.jar'
$groovy = Join-Path $Toolchain 'gradle-8.11.1/lib/groovy-3.0.22.jar'
$codecs = Join-Path $Toolchain 'gradle-8.11.1/lib/groovy-json-3.0.22.jar'
$stubs = Join-Path $qa 'entry-catalog-host/stubs'
$failure = Join-Path $stubs 'org/fingerprintphone/mvp/VpnController.java'
$addresses = Join-Path $project 'tests/route-config-host/InetAddresses.java'
$clock = Join-Path $qa 'personal-entry-import-host/SystemClock.java'
$jsonSources = @(Get-ChildItem -LiteralPath (Join-Path $stubs 'org/json') -File -Filter '*.java' | ForEach-Object FullName)
$sdkClasspath = "$sdk;$snake;$wireguard"
& $javac --release 17 -encoding UTF-8 -proc:none -cp $sdkClasspath -d "$output/prod" `
    (Join-Path $package 'ClashRoute.java') (Join-Path $package 'RouteConfiguration.java') (Join-Path $package 'ProbeIssue.java') $failure
if ($LASTEXITCODE) { throw 'Route override and retry policy compile failed.' }
$testClasspath = "$output/prod;$sdkClasspath;$groovy;$codecs"
& $javac --release 17 -encoding UTF-8 -proc:none -cp $testClasspath -d "$output/test" @jsonSources $addresses $clock `
    (Join-Path $PSScriptRoot 'EntryIpv4RuntimeTest.java')
if ($LASTEXITCODE) { throw 'Route override and retry test compile failed.' }
& $java '-XX:-UsePerfData' -cp "$output/test;$testClasspath" org.fingerprintphone.mvp.EntryIpv4RuntimeTest
exit $LASTEXITCODE
