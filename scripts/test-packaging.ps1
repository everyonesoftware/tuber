#Requires -Version 7.2
Set-StrictMode -Version Latest
$ErrorActionPreference='Stop'
$tokens=$null; $errors=$null
$ast=[System.Management.Automation.Language.Parser]::ParseFile((Join-Path $PSScriptRoot 'build-windows.ps1'),[ref]$tokens,[ref]$errors)
if($errors.Count){throw 'Build script syntax invalid'}
$functions=$ast.FindAll({param($node) $node -is [System.Management.Automation.Language.FunctionDefinitionAst]},$true)
foreach($function in $functions){Invoke-Expression $function.Extent.Text}
$root=Join-Path ([IO.Path]::GetTempPath()) ('yourtube-packaging-'+[guid]::NewGuid())
$null=New-Item -ItemType Directory $root
try {
 $names=@('Tuber.exe','Tuber.dll','YourTube.Core.dll','YourTube.Update.dll','YourTube.Playback.dll','EveryoneSoftware.WindowsCommon.dll','YoutubeExplode.dll','THIRD-PARTY-NOTICES.md','Microsoft.UI.Xaml.dll','Microsoft.WindowsAppRuntime.dll','coreclr.dll','resources.pri')
 foreach($name in $names){[IO.File]::WriteAllText((Join-Path $root $name),'fixture-not-binary')}
 $rejected=$false; try {Assert-NativePayload $root}catch{$rejected=$true}
 if(-not $rejected){throw 'Missing runtime icon accepted'}
 $assets=Join-Path $root 'Assets'
 $null=New-Item -ItemType Directory $assets
 foreach($name in @('tuber-root-cellar.png','tuber-ember-yam.png')){[IO.File]::WriteAllText((Join-Path $assets $name),'fixture-not-binary')}
 [IO.File]::WriteAllText((Join-Path $assets 'Tuber.ico'),'fixture-not-binary')
 $rejected=$false; try {Assert-NativePayload $root}catch{$rejected=$true}
 if(-not $rejected){throw 'Missing alternative theme icon accepted'}
 [IO.File]::WriteAllText((Join-Path $assets 'TuberEmberYam.ico'),'alternative-fixture-not-binary')
 $rejected=$false; try {Assert-NativePayload $root}catch{$rejected=$true}
 if(-not $rejected){throw 'Missing content-addressed Shell icons accepted'}
 $null=New-Item -ItemType Directory (Join-Path $assets 'Shell')
 foreach($name in @('Tuber.ico','TuberEmberYam.ico')) {
  $icon=Join-Path $assets $name
  $hash=(Get-FileHash -LiteralPath $icon -Algorithm SHA256).Hash
  [IO.File]::WriteAllBytes((Join-Path $assets "Shell/$hash.dll"),[byte[]](0x4D,0x5A))
 }
 $ember=Join-Path $assets 'TuberEmberYam.ico'
 $hash=(Get-FileHash -LiteralPath $ember -Algorithm SHA256).Hash
 $shellEmber=Join-Path $assets "Shell/$hash.dll"
 [IO.File]::WriteAllText($shellEmber,'mismatched')
 $rejected=$false; try {Assert-NativePayload $root}catch{$rejected=$true}
 if(-not $rejected){throw 'Non-PE Shell icon library accepted'}
 [IO.File]::WriteAllBytes($shellEmber,[byte[]](0x4D,0x5A))
 Assert-NativePayload $root
 foreach($name in @('YourTube.Playback.dll','EveryoneSoftware.WindowsCommon.dll','YoutubeExplode.dll','THIRD-PARTY-NOTICES.md')) {
  Remove-Item (Join-Path $root $name)
  $rejected=$false;try{Assert-NativePayload $root}catch{$rejected=$true}
  if(-not $rejected){throw "Missing application dependency or notice accepted: $name"}
  [IO.File]::WriteAllText((Join-Path $root $name),'fixture-not-binary')
 }
 [IO.File]::WriteAllText((Join-Path $assets 'Tuber.ico'),'')
 $rejected=$false; try {Assert-NativePayload $root}catch{$rejected=$true}
 if(-not $rejected){throw 'Empty runtime icon accepted'}
 [IO.File]::WriteAllText((Join-Path $assets 'Tuber.ico'),'fixture-not-binary')
 Remove-Item (Join-Path $root 'Microsoft.UI.Xaml.dll')
 $rejected=$false; try {Assert-NativePayload $root}catch{$rejected=$true}
 if(-not $rejected){throw 'Incomplete native payload accepted'}
 $feed=Join-Path $root 'feed.json'
 @{Assets=@(@{PackageId='YourTubeWindows';Version='0.1.1';Type='Full';FileName='YourTubeWindows-0.1.1-win-x64-full.nupkg'})}|ConvertTo-Json -Depth 5|Set-Content $feed
 Assert-Feed $feed '0.1.1'
 $rejected=$false; try {Assert-Feed $feed '0.1.2'}catch{$rejected=$true}
 if(-not $rejected){throw 'Wrong package version accepted'}
 $legacySetup='YourTubeWindows-win-x64-Setup.exe'
 $setup='Tuber-windows-x64-0.1.27.exe'
 $package='YourTubeWindows-0.1.27-win-x64-full.nupkg'
 $feedName='releases.win-x64.json'
 foreach($name in @($legacySetup,$package,$feedName)) {
  [IO.File]::WriteAllText((Join-Path $root $name),"fixture $name")
 }
 $installerHash=(Get-FileHash -LiteralPath (Join-Path $root $legacySetup) -Algorithm SHA256).Hash.ToLowerInvariant()
 Write-ReleaseInventory $root '0.1.27' ('a'*40)
 foreach($retired in @($legacySetup,'Tuber-0.1.27-win-x64-Setup.exe','Tuber-0.1.27-win-x64-full.nupkg')) {
  foreach($name in @($retired,"$retired.sha256")) {
   if(Test-Path -LiteralPath (Join-Path $root $name)) {throw "Retired alias emitted: $name"}
  }
 }
 $manifest=Get-Content -LiteralPath (Join-Path $root 'yourtube-windows.json') -Raw | ConvertFrom-Json
 if($manifest.version -cne '0.1.27' -or $manifest.installer.name -cne $setup -or $manifest.installer.sha256 -cne $installerHash) {throw 'Versioned installer manifest entry incorrect'}
 if($manifest.assets.Count -ne 2 -or $package -cnotin $manifest.assets.name -or $feedName -cnotin $manifest.assets.name -or
    $manifest.PSObject.Properties.Name -ccontains 'fullPackage') {throw 'Current release must retain only the canonical Velopack feed and package'}
 foreach($entry in @($manifest.installer)+@($manifest.assets)) {
  $path=Join-Path $root $entry.name
  $digest=(Get-FileHash -LiteralPath $path -Algorithm SHA256).Hash.ToLowerInvariant()
  if($digest -cne $entry.sha256 -or (Get-Content -LiteralPath "$path.sha256" -Raw).Trim() -cne "$digest  $($entry.name)") {throw "Wrong bytes or checksum: $($entry.name)"}
 }
 'Packaging validators passed accepted and rejected fixtures.'
}finally{Remove-Item $root -Recurse -Force}
foreach($file in @('build-windows.ps1','build-windows-release.ps1','test-windows-native.ps1','test-windows-playback.ps1')){
 $tokens=$null;$errors=$null;$null=[System.Management.Automation.Language.Parser]::ParseFile((Join-Path $PSScriptRoot $file),[ref]$tokens,[ref]$errors)
 if($errors.Count){throw "Invalid PowerShell: $file"}
}
'PowerShell source parsing passed.'

$tokens=$null;$errors=$null
$ast=[System.Management.Automation.Language.Parser]::ParseFile((Join-Path $PSScriptRoot 'test-windows-playback.ps1'),[ref]$tokens,[ref]$errors)
$gate=$ast.Find({param($node) $node -is [System.Management.Automation.Language.FunctionDefinitionAst] -and $node.Name -eq 'Assert-PlaybackCheckout'},$true)
if (-not $gate) { throw 'Missing exact-source playback checkout gate.' }
Invoke-Expression $gate.Extent.Text
$fixture=Join-Path ([IO.Path]::GetTempPath()) ('yourtube-proof-git-'+[guid]::NewGuid())
$null=New-Item -ItemType Directory $fixture
Push-Location $fixture
try {
 git init -q
 'clean' | Set-Content Input.cs
 git add Input.cs
 git -c user.name=Fixture -c user.email=fixture@example.invalid -c commit.gpgsign=false commit -qm 'Playback proof fixture'
 if ($LASTEXITCODE -ne 0) { throw 'Could not create checkout fixture.' }
 $sha=(git rev-parse HEAD).Trim()
 Assert-PlaybackCheckout $sha
 foreach ($case in @('mismatched SHA','modified source','untracked input')) {
  if ($case -eq 'modified source') { 'modified' | Set-Content Input.cs }
  if ($case -eq 'untracked input') { git restore Input.cs; 'extra' | Set-Content Extra.cs }
  $rejected=$false
  try { Assert-PlaybackCheckout $(if ($case -eq 'mismatched SHA') { '0'*40 } else { $sha }) } catch { $rejected=$true }
  if (-not $rejected) { throw "Playback proof accepted $case." }
 }
} finally { Pop-Location; Remove-Item $fixture -Recurse -Force }
'Playback proof checkout gate passed accepted and rejected real Git fixtures.'
