[CmdletBinding()]
param([string]$JavaHome = $env:JAVA_HOME)

$ErrorActionPreference = 'Stop'
if (!$JavaHome) { throw 'Pass -JavaHome pointing at JDK 17.' }

$project = Split-Path -Parent $PSScriptRoot
$java = Join-Path $JavaHome 'bin\java.exe'
$javac = Join-Path $JavaHome 'bin\javac.exe'
$classes = Join-Path $project '.local\signals-host'
$signals = Join-Path $project 'app\src\main\java\org\fingerprintphone\mvp\SignalComparison.java'
$test = Join-Path $PSScriptRoot 'signals-host\SignalComparisonCheck.java'

New-Item -Path $classes -ItemType Directory -Force | Out-Null
& $javac -encoding UTF-8 -d $classes $signals $test
if ($LASTEXITCODE -ne 0) { throw "Signal comparison javac exited with code $LASTEXITCODE." }
& $java -classpath $classes org.fingerprintphone.mvp.SignalComparisonCheck
if ($LASTEXITCODE -ne 0) { throw "Signal comparison tests exited with code $LASTEXITCODE." }
