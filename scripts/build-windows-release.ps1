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
node scripts/prepare-windows-release.mjs --enrich $releases $env:RELEASE_VERSION $env:GITHUB_SHA
