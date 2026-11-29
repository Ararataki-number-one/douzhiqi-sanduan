[CmdletBinding()]
param(
    [Parameter(Mandatory)] [string]$BaselineApk,
    [string]$CandidateApk,
    [string]$SdkRoot,
    [string]$JavaHome,
    [Parameter(Mandatory)] [string]$DebugKeystore
)

$ErrorActionPreference = 'Stop'
if ($PSVersionTable.PSEdition -eq 'Desktop') {
    Add-Type -AssemblyName System.IO.Compression.FileSystem
}
$project = Split-Path -Parent $PSScriptRoot
$toolchain = Join-Path $project '.local\toolchain'
if (!$CandidateApk) {
    $CandidateApk = Join-Path $project 'app\build\outputs\apk\debug\app-debug.apk'
}
if (!$SdkRoot) {
    $SdkRoot = Join-Path $toolchain 'android-sdk'
}
if (!$JavaHome) {
    $JavaHome = Get-ChildItem -LiteralPath $toolchain -Directory -Filter 'jdk-*' |
        Where-Object { Test-Path -LiteralPath (Join-Path $_.FullName 'bin\keytool.exe') } |
        Select-Object -ExpandProperty FullName -First 1
}

$buildTools = Join-Path $SdkRoot 'build-tools\35.0.0'
$apkSigner = Join-Path $buildTools 'apksigner.bat'
$aapt2 = Join-Path $buildTools 'aapt2.exe'
$zipalign = Join-Path $buildTools 'zipalign.exe'
$androidJar = Join-Path $SdkRoot 'platforms\android-35\android.jar'
$keytool = Join-Path $JavaHome 'bin\keytool.exe'
$debugKeystore = (Get-Item -LiteralPath $DebugKeystore).FullName
foreach ($file in @($BaselineApk, $CandidateApk, $apkSigner, $aapt2, $zipalign, $androidJar, $keytool, $debugKeystore)) {
    if (!(Test-Path -LiteralPath $file -PathType Leaf)) {
        throw "Required local file missing: $file"
    }
}
$BaselineApk = (Resolve-Path -LiteralPath $BaselineApk).Path
$CandidateApk = (Resolve-Path -LiteralPath $CandidateApk).Path
$runId = [DateTime]::UtcNow.ToString('yyyyMMddTHHmmssZ') + '-' + [Guid]::NewGuid().ToString('N').Substring(0, 8)
$runDir = Join-Path $project ".local\upgrade-test\$runId"
New-Item -Path $runDir -ItemType Directory -Force | Out-Null
$adminClass = 'org.fingerprintphone.mvp.ProfileAdminReceiver'
$fixtureResources = Join-Path $runDir 'fixture-resources.zip'

function Invoke-SdkTool {
    param([string]$Tool, [string[]]$Arguments)
    $ErrorActionPreference = 'Continue'
    $PSNativeCommandUseErrorActionPreference = $false
    $lines = @(& $Tool @Arguments 2>&1 | ForEach-Object { $_.ToString() })
    return [pscustomobject]@{ ExitCode = $LASTEXITCODE; Lines = $lines }
}

function Invoke-RequiredTool {
    param([string]$Tool, [string[]]$Arguments)
    $result = Invoke-SdkTool -Tool $Tool -Arguments $Arguments
    if ($result.ExitCode -ne 0) {
        throw "SDK fixture preparation failed ($Tool). $($result.Lines -join [Environment]::NewLine)"
    }
}

function Test-ApkContainer {
    param([string]$Path)
    $archive = $null
    try {
        if ((Get-Item -LiteralPath $Path).Length -gt 128MB) {
            return $false
        }
        $archive = [IO.Compression.ZipFile]::OpenRead($Path)
        $names = [Collections.Generic.HashSet[string]]::new([StringComparer]::Ordinal)
        $total = [long]0
        foreach ($entry in $archive.Entries) {
            if (!$names.Add($entry.FullName)) {
                return $false
            }
            $total += $entry.Length
            if ($total -gt 512MB) {
                return $false
            }
        }
        return $names.Contains('AndroidManifest.xml') -and $names.Contains('classes.dex')
    } catch [IO.InvalidDataException] {
        return $false
    } finally {
        if ($archive) { $archive.Dispose() }
    }
}

function Get-XmlDumpElements {
    param([string[]]$Lines, [string]$Name)
    $tag = [regex]::Escape($Name)
    for ($index = 0; $index -lt $Lines.Count; $index++) {
        if ($Lines[$index] -notmatch "^(\s*)E: $tag(?:\s|$)") { continue }
        $depth = $Matches[1].Length
        $end = $index + 1
        while ($end -lt $Lines.Count) {
            if ($Lines[$end] -match '^(\s*)E:' -and $Matches[1].Length -le $depth) { break }
            $end++
        }
        $prefix = (' ' * ($depth + 2)) + 'A: http://schemas.android.com/apk/res/android:'
        $body = $Lines[$index..($end - 1)]
        [pscustomobject]@{
            Lines = $body
            Attributes = @($body | Where-Object { $_.StartsWith($prefix, [StringComparison]::Ordinal) })
        }
    }
}

function Get-XmlDumpAndroidAttribute {
    param($Element, [string]$Name)
    $property = [regex]::Escape($Name)
    foreach ($line in $Element.Attributes) {
        if ($line -match ":$property\([^)]+\)=(.*)$") {
            $value = $Matches[1]
            if ($value -match '^"([^"]*)"') { return $Matches[1] }
            return ($value -split '\s+')[0]
        }
    }
    return $null
}

function Test-AdminReceiver {
    param([string]$Path, [string]$Package, [string[]]$ManifestLines)
    $application = @(Get-XmlDumpElements $ManifestLines 'application')
    if ($application.Count -ne 1 -or (Get-XmlDumpAndroidAttribute $application[0] 'enabled') -eq 'false') {
        return $false
    }
    $admin = @(Get-XmlDumpElements $application[0].Lines 'receiver' | Where-Object {
        $name = Get-XmlDumpAndroidAttribute $_ 'name'
        if ($name -and $name.StartsWith('.')) { $name = "$Package$name" }
        if ($name -and !$name.Contains('.')) { $name = "$Package.$name" }
        $name -ceq $adminClass
    })
    if ($admin.Count -ne 1 -or (Get-XmlDumpAndroidAttribute $admin[0] 'enabled') -eq 'false' -or
        (Get-XmlDumpAndroidAttribute $admin[0] 'exported') -ne 'true' -or
        (Get-XmlDumpAndroidAttribute $admin[0] 'permission') -cne 'android.permission.BIND_DEVICE_ADMIN') {
        return $false
    }
    $metadata = @(Get-XmlDumpElements $admin[0].Lines 'meta-data' | Where-Object {
        (Get-XmlDumpAndroidAttribute $_ 'name') -ceq 'android.app.device_admin'
    })
    if ($metadata.Count -ne 1) { return $false }
    $resource = Get-XmlDumpAndroidAttribute $metadata[0] 'resource'
    if ($resource -notmatch '^@(0x[0-9a-f]+)$') { return $false }
    $resourceId = $Matches[1]
    $resources = Invoke-SdkTool -Tool $aapt2 -Arguments @('dump', 'resources', $Path)
    if ($resources.ExitCode -ne 0) { return $false }
    $resourceFiles = @(
        $matchedResource = $false
        foreach ($line in $resources.Lines) {
            if ($line -match '^\s*resource\s+(0x[0-9a-f]+)\s') {
                $matchedResource = $Matches[1] -eq $resourceId
            } elseif ($matchedResource -and $line -match '\(file\)\s+(\S+)\s+type=XML') {
                $Matches[1]
            }
        }
    )
    if (!$resourceFiles.Count) { return $false }
    foreach ($file in $resourceFiles) {
        $dump = Invoke-SdkTool -Tool $aapt2 -Arguments @('dump', 'xmltree', $Path, '--file', $file)
        $root = $dump.Lines | Where-Object { $_ -match '^\s*E:' } | Select-Object -First 1
        if ($dump.ExitCode -ne 0 -or $root -notmatch '^\s*E: device-admin(?:\s|$)') { return $false }
    }
    return $true
}

function Get-ManifestIdentity {
    param([string]$Path)
    $badging = Invoke-SdkTool -Tool $aapt2 -Arguments @('dump', 'badging', $Path)
    $packageLine = $badging.Lines | Where-Object { $_ -match "^package: name='([^']+)' versionCode='([0-9]+)' versionName='([^']*)'" } |
        Select-Object -First 1
    if ($badging.ExitCode -ne 0 -or !$packageLine) { return $null }
    $match = [regex]::Match($packageLine, "^package: name='([^']+)' versionCode='([0-9]+)' versionName='([^']*)'")
    $version = [long]$match.Groups[2].Value
    $xml = Invoke-SdkTool -Tool $aapt2 -Arguments @('dump', 'xmltree', $Path, '--file', 'AndroidManifest.xml')
    if ($xml.ExitCode -ne 0) { return $null }
    $majorLine = $xml.Lines | Where-Object { $_ -match ':versionCodeMajor\([^)]+\)=(0x[0-9a-fA-F]+|[0-9]+)' } |
        Select-Object -First 1
    if ($majorLine -match ':versionCodeMajor\([^)]+\)=(0x[0-9a-fA-F]+|[0-9]+)') {
        $major = $Matches[1]
        $majorValue = if ($major.StartsWith('0x')) { [Convert]::ToInt64($major.Substring(2), 16) } else { [long]$major }
        $version = ($majorValue -shl 32) -bor $version
    }
    return [pscustomobject]@{
        Package = $match.Groups[1].Value
        VersionCode = $version
        VersionName = $match.Groups[3].Value
        PreservesAdmin = Test-AdminReceiver -Path $Path -Package $match.Groups[1].Value -ManifestLines $xml.Lines
    }
}

function Get-ApkInspection {
    param([string]$Path)
    if (!(Test-ApkContainer $Path)) {
        return [pscustomobject]@{ Status = 'INVALID_APK'; Detail = 'APK ZIP structure is invalid' }
    }
    $check = Invoke-SdkTool -Tool $apkSigner -Arguments @('verify', '--min-sdk-version', '30', '--verbose', '--print-certs', $Path)
    $schemes = @($check.Lines | Where-Object { $_ -match '^Verified using v(?:2|3|3\.1) scheme .+: true$' })
    $signers = @($check.Lines | ForEach-Object {
        if ($_ -match '^Signer #\d+ certificate SHA-256 digest: ([0-9a-fA-F]{64})$') {
            $Matches[1].ToLowerInvariant()
        }
    } | Sort-Object -Unique)
    if ($check.ExitCode -ne 0 -or !$schemes.Count -or !$signers.Count) {
        return [pscustomobject]@{ Status = 'INVALID_SIGNATURE_OR_INTEGRITY'; Detail = ($check.Lines -join ' ') }
    }

    $identity = Get-ManifestIdentity $Path
    if (!$identity -or $identity.VersionCode -le 0) {
        return [pscustomobject]@{ Status = 'INVALID_APK'; Detail = 'AAPT2 could not identify a positive package version' }
    }
    return [pscustomobject]@{
        Status = 'VALID'
        Package = $identity.Package
        VersionCode = $identity.VersionCode
        VersionName = $identity.VersionName
        PreservesAdmin = $identity.PreservesAdmin
        Signers = $signers
        Sha256 = (Get-FileHash -LiteralPath $Path -Algorithm SHA256).Hash.ToLowerInvariant()
    }
}

function Get-UpdateDecision {
    param($Installed, [string]$Path)
    $candidate = Get-ApkInspection $Path
    if ($candidate.Status -ne 'VALID') { return $candidate.Status }
    if ($candidate.Package -cne $Installed.Package) { return 'WRONG_PACKAGE' }
    if (($candidate.Signers -join ',') -cne ($Installed.Signers -join ',')) { return 'WRONG_SIGNER' }
    if ($candidate.VersionCode -le $Installed.VersionCode) { return 'NOT_NEWER' }
    if (!$candidate.PreservesAdmin) { return 'DPC_COMPONENT_UNAVAILABLE' }
    return 'ACCEPT'
}

function Set-TestSignature {
    param([string]$InputApk, [string]$OutputApk, [string]$Keystore, [string]$Alias)
    Invoke-RequiredTool -Tool $apkSigner -Arguments @(
        'sign', '--min-sdk-version', '30', '--v1-signing-enabled', 'false', '--v2-signing-enabled', 'true',
        '--v3-signing-enabled', 'false', '--v4-signing-enabled', 'false',
        '--ks', $Keystore, '--ks-key-alias', $Alias, '--ks-pass', 'pass:android',
        '--key-pass', 'pass:android', '--out', $OutputApk, $InputApk)
}

function Write-DamagedCopy {
    param([string]$InputApk, [string]$OutputApk)
    $bytes = [IO.File]::ReadAllBytes($InputApk)
    $ascii = [Text.Encoding]::GetEncoding(28591).GetString($bytes)
    $entry = 'classes.dex'
    $offset = $ascii.IndexOf($entry, 30, [StringComparison]::Ordinal)
    while ($offset -ge 30) {
        $header = $offset - 30
        $marker = [BitConverter]::ToUInt32($bytes, $header)
        $nameLength = [BitConverter]::ToUInt16($bytes, $header + 26)
        if ($marker -eq 0x04034B50 -and $nameLength -eq $entry.Length) {
            $extraLength = [BitConverter]::ToUInt16($bytes, $header + 28)
            $payload = $offset + $nameLength + $extraLength
            $bytes[$payload + 16] = $bytes[$payload + 16] -bxor 1
            [IO.File]::WriteAllBytes($OutputApk, $bytes)
            return
        }
        $offset = $ascii.IndexOf($entry, $offset + $entry.Length, [StringComparison]::Ordinal)
    }
    throw 'APK ZIP local header for classes.dex was not found.'
}

function New-IdentityFixture {
    param(
        [string]$Name,
        [string]$Package,
        [long]$VersionCode,
        [string]$Keystore,
        [string]$Alias,
        [ValidateSet('Valid', 'Missing', 'Renamed', 'Disabled', 'Unexported', 'WrongPermission', 'NoMetadata', 'WrongMetadata')]
        [string]$AdminShape = 'Valid'
    )
    $signed = Join-Path $runDir "$Name.apk"
    $manifest = Join-Path $runDir "$Name.xml"
    $unsigned = Join-Path $runDir "$Name-unsigned.apk"
    $aligned = Join-Path $runDir "$Name-aligned.apk"
    $receiver = ''
    if ($AdminShape -ne 'Missing') {
        $name = if ($AdminShape -eq 'Renamed') { '.OtherAdminReceiver' } else { $adminClass }
        $enabled = if ($AdminShape -eq 'Disabled') { 'false' } else { 'true' }
        $exported = if ($AdminShape -eq 'Unexported') { 'false' } else { 'true' }
        $permission = if ($AdminShape -eq 'WrongPermission') { 'android.permission.INTERNET' } else { 'android.permission.BIND_DEVICE_ADMIN' }
        $metadata = switch ($AdminShape) {
            'NoMetadata' { '' }
            'WrongMetadata' { '<meta-data android:name="android.app.device_admin" android:resource="@xml/fixture_wrong_admin" />' }
            default { '<meta-data android:name="android.app.device_admin" android:resource="@xml/fixture_admin" />' }
        }
        $receiver = @"
        <receiver android:name="$name" android:enabled="$enabled" android:exported="$exported" android:permission="$permission">
            $metadata
            <intent-filter>
                <action android:name="android.app.action.DEVICE_ADMIN_ENABLED"/>
                <action android:name="android.app.action.PROFILE_PROVISIONING_COMPLETE"/>
            </intent-filter>
        </receiver>
"@
    }
    $xml = @"
<manifest xmlns:android="http://schemas.android.com/apk/res/android" package="$Package">
    <application android:hasCode="false" android:testOnly="true" android:label="DO NOT INSTALL - Upgrade Preview Fixture">
        $receiver
    </application>
</manifest>
"@
    [IO.File]::WriteAllText($manifest, $xml)
    Invoke-RequiredTool -Tool $aapt2 -Arguments @(
        'link', '-o', $unsigned, '-I', $androidJar, '--manifest', $manifest,
        '--min-sdk-version', '30', '--target-sdk-version', '35',
        '--version-code', "$VersionCode", '--version-name', '0.3.0-test-preview', $fixtureResources)
    $archive = [IO.Compression.ZipFile]::Open($unsigned, [IO.Compression.ZipArchiveMode]::Update)
    try {
        $source = [IO.Compression.ZipFile]::OpenRead($BaselineApk)
        try {
            $sourceDex = $source.GetEntry('classes.dex').Open()
            $fixtureDex = $archive.CreateEntry('classes.dex').Open()
            try {
                $sourceDex.CopyTo($fixtureDex)
            } finally {
                $fixtureDex.Dispose()
                $sourceDex.Dispose()
            }
        } finally {
            $source.Dispose()
        }
    } finally {
        $archive.Dispose()
    }
    Invoke-RequiredTool -Tool $zipalign -Arguments @('-f', '4', $unsigned, $aligned)
    Set-TestSignature -InputApk $aligned -OutputApk $signed -Keystore $Keystore -Alias $Alias
    return $signed
}

$oldJavaHome = $env:JAVA_HOME
try {
    $env:JAVA_HOME = $JavaHome
    $fixtureResDirectory = Join-Path $runDir 'fixture-res'
    $fixtureXmlDirectory = Join-Path $fixtureResDirectory 'xml'
    New-Item -Path $fixtureXmlDirectory -ItemType Directory -Force | Out-Null
    [IO.File]::WriteAllText((Join-Path $fixtureXmlDirectory 'fixture_admin.xml'), '<device-admin><uses-policies /></device-admin>')
    [IO.File]::WriteAllText((Join-Path $fixtureXmlDirectory 'fixture_wrong_admin.xml'), '<wrong-admin />')
    Invoke-RequiredTool -Tool $aapt2 -Arguments @('compile', '--dir', $fixtureResDirectory, '-o', $fixtureResources)
    $before = Get-ApkInspection $BaselineApk
    $after = Get-ApkInspection $CandidateApk
    if ($before.Status -ne 'VALID' -or $after.Status -ne 'VALID') {
        throw 'Baseline and candidate must be readable APKs with verified signatures.'
    }
    if ($before.Package -cne 'org.fingerprintphone.mvp') {
        throw 'The baseline package is not Fingerprint Phone.'
    }
    if ($after.VersionCode -le $before.VersionCode) {
        throw 'Build a candidate with a higher versionCode before running this suite.'
    }

    $otherKeystore = Join-Path $runDir 'fixture-only.keystore'
    Invoke-RequiredTool -Tool $keytool -Arguments @(
        '-genkeypair', '-noprompt', '-keystore', $otherKeystore, '-storetype', 'PKCS12',
        '-storepass', 'android', '-keypass', 'android', '-alias', 'wrong-signer',
        '-keyalg', 'RSA', '-keysize', '2048', '-validity', '14',
        '-dname', 'CN=Wrong-Signature Test Fixture,O=Fingerprint Phone,C=US')
    if ($after.VersionCode -ge [int]::MaxValue) {
        throw 'The minimal preview fixture needs a versionCode below the 32-bit limit.'
    }
    $nextCode = $after.VersionCode + 1
    $fixture = @{ VersionCode = $nextCode; Keystore = $debugKeystore; Alias = 'androiddebugkey' }
    $preview = New-IdentityFixture -Name 'preview-only-next' -Package $after.Package @fixture
    $invalidAdmins = @{}
    foreach ($shape in @('Missing', 'Renamed', 'Disabled', 'Unexported', 'WrongPermission', 'NoMetadata', 'WrongMetadata')) {
        $invalidAdmins[$shape] = New-IdentityFixture -Name "admin-$($shape.ToLowerInvariant())" -Package $after.Package -AdminShape $shape @fixture
    }
    $wrongPackage = New-IdentityFixture -Name 'wrong-package-next' -Package 'org.fingerprintphone.upgradefixture' @fixture
    $fixture.Keystore = $otherKeystore
    $fixture.Alias = 'wrong-signer'
    $wrongSigner = New-IdentityFixture -Name 'wrong-signer-next' -Package $after.Package @fixture

    $damage = Join-Path $runDir 'tampered-next.apk'
    Write-DamagedCopy -InputApk $preview -OutputApk $damage
    $damagedManifest = Get-ManifestIdentity $damage
    if (!$damagedManifest -or $damagedManifest.Package -cne $after.Package -or
        $damagedManifest.VersionCode -ne $nextCode) {
        throw 'Corruption fixture did not retain the original manifest.'
    }
    $invalid = Join-Path $runDir 'not-an-apk.apk'
    [IO.File]::WriteAllText($invalid, 'This intentionally is not an Android APK.')

    $cases = @(
        @{ Name = 'Same signer, newer version'; Installed = $before; Apk = $CandidateApk; Expected = 'ACCEPT' }
        @{ Name = 'Same signer, newer preview-only fixture'; Installed = $after; Apk = $preview; Expected = 'ACCEPT' }
        @{ Name = 'Wrong signer, same package and newer version'; Installed = $after; Apk = $wrongSigner; Expected = 'WRONG_SIGNER' }
        @{ Name = 'Wrong package, same signer and newer version'; Installed = $after; Apk = $wrongPackage; Expected = 'WRONG_PACKAGE' }
        @{ Name = 'Equal version'; Installed = $after; Apk = $CandidateApk; Expected = 'NOT_NEWER' }
        @{ Name = 'Downgrade from the new version'; Installed = $after; Apk = $BaselineApk; Expected = 'NOT_NEWER' }
        @{ Name = 'Signed APK with DEX payload edited after signing'; Installed = $after; Apk = $damage; Expected = 'INVALID_SIGNATURE_OR_INTEGRITY' }
        @{ Name = 'Invalid file named .apk'; Installed = $after; Apk = $invalid; Expected = 'INVALID_APK' }
    ) + @(
        foreach ($shape in @('Missing', 'Renamed', 'Disabled', 'Unexported', 'WrongPermission', 'NoMetadata', 'WrongMetadata')) {
            @{ Name = "Same signer, newer with $shape work-profile admin"; Installed = $after; Apk = $invalidAdmins[$shape]; Expected = 'DPC_COMPONENT_UNAVAILABLE' }
        }
    )
    $results = @(
        foreach ($case in $cases) {
            $decision = Get-UpdateDecision -Installed $case.Installed -Path $case.Apk
            [pscustomobject]@{
                Case = $case.Name
                Expected = $case.Expected
                Result = $decision
                Pass = $decision -ceq $case.Expected
            }
        }
    )
    if ((Get-FileHash $BaselineApk -Algorithm SHA256).Hash.ToLowerInvariant() -cne $before.Sha256 -or
        (Get-FileHash $CandidateApk -Algorithm SHA256).Hash.ToLowerInvariant() -cne $after.Sha256) {
        throw 'An original APK changed during fixture generation.'
    }
    $out = [pscustomobject]@{
        Scope = 'Windows Android SDK metadata and signature verification'
        Baseline = $before
        Candidate = $after
        Fixtures = [pscustomobject]@{
            PreviewOnly = $preview
            WrongSigner = $wrongSigner
            WrongPackage = $wrongPackage
            Tampered = $damage
            Invalid = $invalid
            InvalidAdmins = $invalidAdmins
        }
        Results = $results
    }
    $report = Join-Path $runDir 'report.json'
    $out | ConvertTo-Json -Depth 5 | Set-Content -LiteralPath $report -Encoding utf8
    $results | Format-Table -AutoSize
    Write-Output "Baseline $($before.VersionName) ($($before.VersionCode)): $($before.Sha256)"
    Write-Output "Candidate $($after.VersionName) ($($after.VersionCode)): $($after.Sha256)"
    Write-Output "Host-only report: $report"
    if (@($results | Where-Object { !$_.Pass }).Count) {
        throw 'One or more Windows host upgrade cases did not match policy.'
    }
} finally {
    $env:JAVA_HOME = $oldJavaHome
}
