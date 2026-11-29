[CmdletBinding()]
param(
    [Parameter(Mandatory)] [string]$ApkPath,
    [Parameter(Mandatory)] [ValidatePattern('^[0-9a-fA-F]{64}$')] [string]$ExpectedSha256,
    [Parameter(Mandatory)] [ValidateRange(1,2147483647)] [int]$VersionCode,
    [Parameter(Mandatory)] [ValidatePattern('^[0-9]+(?:\.[0-9]+){1,3}(?:-[a-zA-Z0-9][a-zA-Z0-9.-]*)?$')] [string]$VersionName,
    [ValidatePattern('^[A-Za-z0-9][A-Za-z0-9-]*/[A-Za-z0-9_][A-Za-z0-9_.-]*$')] [string]$Repository = 'Ararataki-number-one/douzhiqi-sanduan',
    [string]$SdkRoot = $env:ANDROID_SDK_ROOT,
    [string]$JavaHome = $env:JAVA_HOME,
    [string]$AdditionalNotesPath,
    [switch]$Stage
)

# Offline verification by default. Even -Stage writes only the audited release
# bundle. The gh commands below are printed for the logged-in publisher.
$ErrorActionPreference = 'Stop'
$assetName = 'douzhiqi-sanduan-update.apk'
$packageId = 'org.fingerprintphone.mvp'
$signerPin = '7a82f9293e598d2d3179dcd20c48b812e8725112e8f0fae10cc650e35dd574eb'
$tag = 'v' + $VersionName
$sha = $ExpectedSha256.ToLowerInvariant()

function Require-OrdinaryFile([string]$Path) {
    $file = Get-Item -LiteralPath $Path
    if ($file.PSIsContainer -or ($file.Attributes -band [IO.FileAttributes]::ReparsePoint)) {
        throw 'Expected a regular local file, without a Windows reparse point.'
    }
    $file
}

if (!$SdkRoot) { $SdkRoot = $env:ANDROID_HOME }
if (!$SdkRoot) { $SdkRoot = Join-Path $PSScriptRoot '.local/toolchain/android-sdk' }
if (!$JavaHome) { $JavaHome = Join-Path $PSScriptRoot '.local/toolchain/jdk-17.0.21.1+2' }
$buildTools = Join-Path $SdkRoot 'build-tools/35.0.0'
$aapt = (Require-OrdinaryFile (Join-Path $buildTools 'aapt2.exe')).FullName
$apksigner = (Require-OrdinaryFile (Join-Path $buildTools 'apksigner.bat')).FullName
$env:JAVA_HOME = Split-Path -Parent (Split-Path -Parent (Require-OrdinaryFile (Join-Path $JavaHome 'bin/java.exe')).FullName)

$source = Require-OrdinaryFile $ApkPath
if ($source.Extension -ine '.apk') { throw 'Select the exact already-signed .apk to audit.' }
if ((Get-FileHash -LiteralPath $source.FullName -Algorithm SHA256).Hash -ine $sha) {
    throw 'The chosen APK SHA-256 differs from the expected build.'
}
$signerReceipt = @(& $apksigner verify --print-certs $source.FullName)
$signerDigests = @($signerReceipt | Where-Object { $_ -match '^Signer #[0-9]+ certificate SHA-256 digest:' })
if ($LASTEXITCODE -ne 0 -or $signerDigests.Count -ne 1 -or
    $signerDigests[0] -ine "Signer #1 certificate SHA-256 digest: $signerPin") {
    throw 'APK verification failed or the signing certificate differs from installed versions.'
}

$badging = @(& $aapt dump badging $source.FullName)
if ($LASTEXITCODE) { throw 'aapt2 could not inspect the signed APK.' }
$packageLines = @($badging | Where-Object { $_.StartsWith('package: ') })
if ($packageLines.Count -ne 1 -or $packageLines[0] -notmatch "^package: name='([^']+)' versionCode='([0-9]+)' versionName='([^']+)'" -or
    $Matches[1] -cne $packageId -or [int]$Matches[2] -ne $VersionCode -or $Matches[3] -cne $VersionName) {
    throw 'APK package or version differs from the requested release.'
}
$xmlTree = @(& $aapt dump xmltree $source.FullName --file AndroidManifest.xml)
if ($LASTEXITCODE) { throw 'aapt2 could not inspect the signed manifest.' }
if ($xmlTree | Where-Object { $_ -match 'android:(testOnly|versionCodeMajor)\(' -and $_ -notmatch '=(false|0|0x0)\s*$' }) {
    throw 'Test-only APKs and nonzero version-code-high APKs are outside this release workflow.'
}
$isDebuggable = $badging -contains 'application-debuggable'

function Test-Archive([string]$Path) {
    $paths = [Collections.Generic.HashSet[string]]::new([StringComparer]::Ordinal)
    $zip = [IO.Compression.ZipFile]::OpenRead($Path)
    try {
        foreach ($entry in $zip.Entries) {
            $name = $entry.FullName
            if (!$name -or $name[0] -eq '/' -or $name -match '[:\\]|(?:^|/)\.\.?(/|$)' -or
                (($entry.ExternalAttributes -shr 16) -band 0xf000) -eq 0xa000 -or !$paths.Add($name)) {
                throw 'The APK contains an unsafe or ambiguous archive path.'
            }
            if ($name -match '(?i)(^|/)(\.local|runtime-qa|test[-_]?fixtures?|\.git)(/|$)|(?:^|/)\.env(?:\.[^/]+)?$|\.(apk|jks|keystore|p12|pfx|pem|key|dzq3|log)$' -or
                $name -match '(?i)^assets/.*(lab[-_]?fixture|synthetic[-_]?ca|test[-_]?credential|subscription\.|nodes?\.(yaml|yml|json)|route\.v[0-9])') {
                throw 'The APK contains a private path, nested APK, or fixture that must remain local.'
            }
            if ($name -match '(^classes[0-9]*\.dex$)|(^assets/.*\.(json|ya?ml|txt|conf|ini|toml|html)$)') {
                $reader = [IO.StreamReader]::new($entry.Open(),[Text.Encoding]::UTF8)
                try {
                    $payload = $reader.ReadToEnd()
                    if ($payload -match 'Lorg/fingerprintphone/qa/|BEGIN (?:RSA |EC |OPENSSH )?PRIVATE KEY|github_pat_[A-Za-z0-9_]{16,}|gh[pousr]_[A-Za-z0-9_]{16,}|mve3-synthetic-password|synthetic-profile-fixture') {
                        throw 'The APK contains a recognizable private key, access token, or test fixture payload.'
                    }
                } finally { $reader.Dispose() }
            }
        }
        if (!$paths.Contains('AndroidManifest.xml') -or !$paths.Contains('classes.dex')) {
            throw 'The signed archive lacks the application manifest or executable.'
        }
        $paths.Count
    } finally { $zip.Dispose() }
}

$entryCount = Test-Archive $source.FullName
$manifest = "$sha  $assetName`n"
$notes = @(
    "# 斗之气三段 $VersionName"
    ''
    "- Android 版本码 $VersionCode"
    "- 应用包名 ``$packageId``"
    "- 安装包 ``$assetName``"
    '- 覆盖升级沿用原签名。用应用的本地安装包校验入口选取下载文件，再由 Android 确认安装。'
    '- GitHub 发布页提供 APK 下载。支持 GitHub 更新的版本可从「版本与更新」检查公开发布。'
)
if ($isDebuggable) { $notes += '- 此 APK 为可调试的开发构建。' }
if ($AdditionalNotesPath) {
    $explicitNotes = Require-OrdinaryFile $AdditionalNotesPath
    if ($explicitNotes.Extension -ine '.md' -and $explicitNotes.Extension -ine '.txt') {
        throw 'Provide only an explicitly reviewed Markdown or text release note.'
    }
    $extra = [IO.File]::ReadAllText($explicitNotes.FullName,[Text.Encoding]::UTF8).Trim()
    if ($extra -match '(?i)BEGIN (?:RSA |EC |OPENSSH )?PRIVATE KEY|github_pat_[a-z0-9_]{16,}|gh[pousr]_[a-z0-9_]{16,}|\b(?:work[/\\])?\.local[/\\]|https?://[^\s]+[?&](?:token|key|auth|password)=' ) {
        throw 'The note appears to contain local paths, an access token, or a private key.'
    }
    if ($extra) { $notes += @('',$extra) }
}
$notesText = ($notes -join "`n") + "`n"

$outputRoot = Get-Item -LiteralPath (Join-Path $PSScriptRoot '../../outputs')
if (!$outputRoot.PSIsContainer -or ($outputRoot.Attributes -band [IO.FileAttributes]::ReparsePoint)) {
    throw 'The workspace outputs directory must be a normal local directory.'
}
$stageRoot = Join-Path $outputRoot.FullName "GitHub-release-$tag"
$assetPath = Join-Path $stageRoot $assetName
$manifestPath = Join-Path $stageRoot 'SHA256SUMS.txt'
$notesPath = Join-Path $stageRoot 'RELEASE_NOTES.md'

function Write-ExactText([string]$Path,[string]$Contents) {
    if (Test-Path -LiteralPath $Path) {
        $existing = Require-OrdinaryFile $Path
        if ([IO.File]::ReadAllText($existing.FullName,[Text.Encoding]::UTF8) -cne $Contents) {
            throw 'The staging folder already contains a different manifest or release note.'
        }
        return
    }
    $newFile = [IO.File]::Open($Path,[IO.FileMode]::CreateNew,[IO.FileAccess]::Write,[IO.FileShare]::None)
    try {
        $writer = [IO.StreamWriter]::new($newFile,[Text.UTF8Encoding]::new($false))
        try { $writer.Write($Contents) } finally { $writer.Dispose() }
    } finally { $newFile.Dispose() }
}

if ($Stage) {
    $stageDirectory = New-Item -ItemType Directory -Path $stageRoot -Force
    if ($stageDirectory.Attributes -band [IO.FileAttributes]::ReparsePoint) { throw 'Do not stage into a linked directory.' }
    $expectedFiles = @($assetName,'SHA256SUMS.txt','RELEASE_NOTES.md')
    if (Get-ChildItem -LiteralPath $stageRoot -Force | Where-Object { $_.PSIsContainer -or $_.Name -cnotin $expectedFiles }) {
        throw 'Unrelated files will not be mixed into the release staging folder.'
    }
    if (!(Test-Path -LiteralPath $assetPath)) {
        $temporary = Join-Path $PSScriptRoot ('.release-audit-' + [guid]::NewGuid().ToString('N') + '.apk')
        try {
            [IO.File]::Copy($source.FullName,$temporary,$false)
            if ((Get-FileHash -LiteralPath $temporary -Algorithm SHA256).Hash -ine $sha) {
                throw 'The copied bytes differ from the verified release APK.'
            }
            [IO.File]::Move($temporary,$assetPath)
        } finally {
            if ([IO.File]::Exists($temporary)) { [IO.File]::Delete($temporary) }
        }
    }
    $staged = Require-OrdinaryFile $assetPath
    if ((Get-FileHash -LiteralPath $staged.FullName -Algorithm SHA256).Hash -ine $sha) {
        throw 'The staging folder already contains a different APK.'
    }
    Write-ExactText $manifestPath $manifest
    Write-ExactText $notesPath $notesText
}

function Quote-Argument([string]$Value) { "'" + $Value.Replace("'","''") + "'" }
$repoArg = Quote-Argument $Repository
$tagArg = Quote-Argument $tag
$titleArg = Quote-Argument "斗之气三段 $VersionName"
$assetArg = Quote-Argument $assetPath
$manifestArg = Quote-Argument $manifestPath
$notesArg = Quote-Argument $notesPath

[pscustomobject]@{
    Mode = $(if ($Stage) { 'Staged' } else { 'DryRun' })
    Package = $packageId
    VersionName = $VersionName
    VersionCode = $VersionCode
    Debuggable = $isDebuggable
    SigningCertificateSha256 = $signerPin
    ApkSha256 = $sha
    ArchiveEntriesAudited = $entryCount
    StagingDirectory = $stageRoot
    ReleasePage = "https://github.com/$Repository/releases/tag/$tag"
    LatestAssetUrl = "https://github.com/$Repository/releases/latest/download/$assetName"
    CreateDraftCommand = "gh release create $tagArg $assetArg $manifestArg --repo $repoArg --target main --draft --title $titleArg --notes-file $notesArg"
    InspectDraftCommand = "gh release view $tagArg --repo $repoArg --json tagName,isDraft,assets,url"
    PublishDraftCommand = "gh release edit $tagArg --repo $repoArg --draft=false --latest"
} | Format-List
