#Requires -Version 7.2
[CmdletBinding()]
param([Parameter(Mandatory)][ValidatePattern('^0\.1\.[1-9][0-9]{0,4}$')][string]$Version,
      [Parameter(Mandatory)][ValidatePattern('^[a-f0-9]{40}$')][string]$SourceSha,
      [string]$OutputDirectory = 'artifacts/windows')
Set-StrictMode -Version Latest
$ErrorActionPreference = 'Stop'

function Assert-NativePayload([string]$Directory) {
    foreach ($name in @('Tuber.exe','Tuber.dll','YourTube.Core.dll','YourTube.Update.dll','YourTube.Playback.dll','EveryoneSoftware.WindowsCommon.dll','YoutubeExplode.dll','THIRD-PARTY-NOTICES.md','Microsoft.UI.Xaml.dll','Microsoft.WindowsAppRuntime.dll','coreclr.dll','resources.pri','Assets/Tuber.ico','Assets/TuberEmberYam.ico','Assets/tuber-root-cellar.png','Assets/tuber-ember-yam.png')) {
        $path = Join-Path $Directory $name
        if (-not (Test-Path -LiteralPath $path -PathType Leaf) -or (Get-Item -LiteralPath $path).Length -eq 0) { throw "Missing native publish payload: $name" }
    }
    foreach ($name in @('Tuber.ico','TuberEmberYam.ico')) {
        $digest = (Get-FileHash -LiteralPath (Join-Path $Directory "Assets/$name") -Algorithm SHA256).Hash
        $shellIcon = Join-Path $Directory "Assets/Shell/$digest.dll"
        if (-not (Test-Path -LiteralPath $shellIcon -PathType Leaf)) { throw "Missing embedded Shell icon: $name" }
        $stream = [IO.File]::OpenRead($shellIcon)
        try {
            if ($stream.ReadByte() -ne 0x4D -or $stream.ReadByte() -ne 0x5A) { throw "Invalid Shell icon library: $name" }
        } finally { $stream.Dispose() }
    }
}
function Assert-Feed([string]$Path, [string]$ExpectedVersion) {
    $feed = Get-Content -LiteralPath $Path -Raw | ConvertFrom-Json
    $assets = @($feed.Assets)
    if ($assets.Count -ne 1) { throw 'Expected exactly one full Windows package' }
    $asset = $assets[0]
    if ($asset.PackageId -cne 'YourTubeWindows' -or $asset.Version -cne $ExpectedVersion -or $asset.Type -cne 'Full' -or $asset.FileName -cne "YourTubeWindows-$ExpectedVersion-win-x64-full.nupkg") { throw 'Unexpected Windows package identity' }
}

function Write-ReleaseInventory([string]$Releases, [string]$Version, [string]$SourceSha) {
    $legacySetup = 'YourTubeWindows-win-x64-Setup.exe'
    $assets = foreach ($name in @($legacySetup,"YourTubeWindows-$Version-win-x64-full.nupkg",'releases.win-x64.json')) {
        $path = Join-Path $Releases $name
        if (-not (Test-Path -LiteralPath $path -PathType Leaf)) { throw "Missing packaged asset: $name" }
        $digest = (Get-FileHash -Algorithm SHA256 -LiteralPath $path).Hash.ToLowerInvariant()
        "$digest  $name" | Set-Content -LiteralPath "$path.sha256" -Encoding utf8NoBOM
        @{name=$name;sha256=$digest}
    }
    # Keep the original name and inventory shape for installed changelog readers.
    $setup = "Tuber-$Version-win-x64-Setup.exe"
    $setupPath = Join-Path $Releases $setup
    [IO.File]::Copy((Join-Path $Releases $legacySetup), $setupPath)
    $setupDigest = $assets[0].sha256
    "$setupDigest  $setup" | Set-Content -LiteralPath "$setupPath.sha256" -Encoding utf8NoBOM
    $fullPackage = "Tuber-$Version-win-x64-full.nupkg"
    $fullPath = Join-Path $Releases $fullPackage
    [IO.File]::Copy((Join-Path $Releases $assets[1].name), $fullPath)
    $fullDigest = $assets[1].sha256
    "$fullDigest  $fullPackage" | Set-Content -LiteralPath "$fullPath.sha256" -Encoding utf8NoBOM
    @{schemaVersion=1;platform='windows';packageId='YourTubeWindows';channel='win-x64';version=$Version;tag="v$Version";sourceSha=$SourceSha;assets=$assets;installer=@{name=$setup;sha256=$setupDigest};fullPackage=@{name=$fullPackage;sha256=$fullDigest}} | ConvertTo-Json -Depth 6 | Set-Content -LiteralPath (Join-Path $Releases 'yourtube-windows.json') -Encoding utf8NoBOM
}

if (-not $IsWindows) { throw 'A distributable requires a real native Windows build; Linux compilation is not packaging.' }
if ([int]$Version.Split('.')[2] -gt 65534) { throw 'Version exceeds assembly component limit' }
$repo = Split-Path -Parent $PSScriptRoot
Push-Location $repo
try {
    if ((git rev-parse HEAD).Trim() -cne $SourceSha) { throw 'Source revision does not match checkout' }
    if (@(git status --porcelain --untracked-files=all).Count -ne 0) { throw 'Release inputs must be clean, including untracked files' }
    $output = [IO.Path]::GetFullPath($OutputDirectory)
    if ((Test-Path $output) -and @(Get-ChildItem $output -Force).Count -gt 0) { throw 'Packaging output must be new/empty' }
    $publish = Join-Path $output 'publish'
    $releases = Join-Path $output 'releases'
    $null = New-Item -ItemType Directory -Force $publish,$releases
    dotnet publish apps/windows/YourTube.App/YourTube.App.csproj -c Release -r win-x64 --self-contained true -p:Version=$Version -p:InformationalVersion="$Version+$SourceSha" -p:IncludeSourceRevisionInInformationalVersion=false -o $publish
    if ($LASTEXITCODE -ne 0) { throw 'Native Windows publish failed' }
    Assert-NativePayload $publish
    foreach ($name in @('Tuber.ico','TuberEmberYam.ico')) {
        $ico = Join-Path $publish "Assets/$name"
        $digest = (Get-FileHash -LiteralPath $ico -Algorithm SHA256).Hash
        node (Join-Path $PSScriptRoot 'verify-windows-icon-library.mjs') $ico (Join-Path $publish "Assets/Shell/$digest.dll")
        if ($LASTEXITCODE -ne 0) { throw "Embedded Shell icon does not match $name" }
    }
    $productVersion = (Get-Item (Join-Path $publish 'Tuber.exe')).VersionInfo.ProductVersion
    if ($productVersion -cne "$Version+$SourceSha") { throw 'Published executable has incorrect source/version identity' }
    dotnet tool restore
    if ($LASTEXITCODE -ne 0) { throw 'Pinned Velopack tool restore failed' }
    # Velopack only retargets managed shortcuts if their legacy target no longer exists.
    dotnet tool run vpk -- pack --packId YourTubeWindows --packVersion $Version --packDir $publish --mainExe Tuber.exe --packTitle Tuber --packAuthors 'Dan Schulte' --channel win-x64 --runtime win-x64 --delta None --outputDir $releases
    if ($LASTEXITCODE -ne 0) { throw 'Velopack packaging failed' }
    Assert-Feed (Join-Path $releases 'releases.win-x64.json') $Version
    Write-ReleaseInventory $releases $Version $SourceSha
} finally { Pop-Location }
