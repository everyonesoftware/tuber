$ErrorActionPreference = 'Stop'
$PSNativeCommandUseErrorActionPreference = $true

./scripts/test-packaging.ps1
dotnet test apps/windows/YourTube.Core.Tests/YourTube.Core.Tests.csproj -c Release
dotnet test apps/windows/YourTube.Update.Tests/YourTube.Update.Tests.csproj -c Release
dotnet test apps/windows/YourTube.Playback.Tests/YourTube.Playback.Tests.csproj -c Release
dotnet run --project apps/windows/validation/YourTube.App.Validation.csproj -c Release
node --test apps/windows/YourTube.Update.Tests/panel-contracts.test.mjs

./scripts/build-windows.ps1 -Version $env:RELEASE_VERSION -SourceSha $env:GITHUB_SHA -OutputDirectory (Split-Path -Parent $env:RELEASE_ARTIFACT_DIR)
$releases = $env:RELEASE_ARTIFACT_DIR
$manifest = Get-Content -LiteralPath (Join-Path $releases 'yourtube-windows.json') -Raw | ConvertFrom-Json
./scripts/test-windows-native.ps1 -InstallerPath (Join-Path $releases $manifest.installer.name) -EvidenceDirectory artifacts/native-smoke
if ($LASTEXITCODE -ne 0) { throw 'Fresh Windows installation smoke failed.' }
# Exercise Setup's in-place switch from the last verified Windows release under the former brand.
$legacyVersion = '0.1.115'
$legacyHash = 'dae3710d754c6dfac37a786f820816c377c82def9cf841bb13f66d5556abfb5c'
$legacyName = "YourTubeWindows-$legacyVersion-win-x64-Setup.exe"
$legacyPath = Join-Path $env:RUNNER_TEMP $legacyName
try {
    Invoke-WebRequest -Uri "https://github.com/everyonesoftware/tuber/releases/download/v$legacyVersion/$legacyName" -OutFile $legacyPath -TimeoutSec 180
    ./scripts/test-windows-native.ps1 -InstallerPath (Join-Path $releases $manifest.installer.name) -PreviousInstallerPath $legacyPath -PreviousInstallerSha256 $legacyHash -EvidenceDirectory artifacts/native-smoke/legacy-upgrade
    if ($LASTEXITCODE -ne 0) { throw 'Legacy Windows upgrade smoke failed.' }
} finally {
    if (Test-Path -LiteralPath $legacyPath) { Remove-Item -LiteralPath $legacyPath -Force }
}
node scripts/prepare-windows-release.mjs --enrich $releases $env:RELEASE_VERSION $env:GITHUB_SHA
