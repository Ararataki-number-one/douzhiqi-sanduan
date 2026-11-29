[CmdletBinding()]
param([string]$JavaHome = $env:JAVA_HOME)

$ErrorActionPreference = 'Stop'
if (!$JavaHome) { throw 'Pass -JavaHome pointing at JDK 17.' }

$project = Split-Path -Parent $PSScriptRoot
$java = Join-Path $JavaHome 'bin\java.exe'
$javac = Join-Path $JavaHome 'bin\javac.exe'
$dependency = Join-Path $project '.local\backup-crypto\bcprov-jdk15to18-1.87.jar'
$classes = Join-Path $project '.local\backup-crypto\test-classes'
$codec = Join-Path $project 'app\src\main\java\org\fingerprintphone\mvp\EncryptedBackup.java'
$documentScope = Join-Path $project 'app\src\main\java\org\fingerprintphone\mvp\BackupDocumentScope.java'
$test = Join-Path $PSScriptRoot 'backup-host\EncryptedBackupCheck.java'
if (!(Test-Path -LiteralPath $dependency -PathType Leaf)) {
    throw 'Place the verified Bouncy Castle 1.87 JAR in .local\backup-crypto before testing.'
}

New-Item -Path $classes -ItemType Directory -Force | Out-Null
& $javac -encoding UTF-8 -classpath $dependency -d $classes $codec $documentScope $test
if ($LASTEXITCODE -ne 0) { throw "Backup test javac exited with code $LASTEXITCODE." }
& $java -Xmx160m -classpath "$classes;$dependency" org.fingerprintphone.mvp.EncryptedBackupCheck
if ($LASTEXITCODE -ne 0) { throw "Backup tests exited with code $LASTEXITCODE." }
