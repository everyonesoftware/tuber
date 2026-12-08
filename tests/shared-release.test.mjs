import test from 'node:test';
import assert from 'node:assert/strict';
import { existsSync, mkdirSync, mkdtempSync, readFileSync, rmSync, writeFileSync } from 'node:fs';
import { spawnSync } from 'node:child_process';
import { tmpdir } from 'node:os';
import { join } from 'node:path';

const root = new URL('..',import.meta.url);
const read = path => readFileSync(new URL(path,root),'utf8');

test('shared release config preserves Android-only tags and both native gates', () => {
  const config = JSON.parse(read('.github/release.json'));
  assert.equal(config.androidOnlyTagSuffix,'-android');
  const windows = read(config.platforms.windows.script);
  const packageAt = windows.indexOf('/build-windows.ps1');
  const smokeAt = windows.indexOf('/test-windows-native.ps1');
  const enrichAt = windows.indexOf('/prepare-windows-release.mjs');
  assert.ok(packageAt >= 0 && packageAt < smokeAt && smokeAt < enrichAt);
  assert.match(windows,/dotnet test apps\/windows\/YourTube.Playback.Tests\//);
  assert.match(windows,/dotnet run --project apps\/windows\/validation\//);
  assert.match(read(config.platforms.android.script),/test-android-native\.sh/);
  assert.match(read(config.verify),/node --test tests\/\*\.test\.mjs/);
});

test('Tuber opts into full Git commit-count release versions', () => {
  const config = JSON.parse(read('.github/release.json'));
  assert.equal(config.versionSource, 'git-commit-count');
  assert.equal(config.versionOffset ?? 0, 0);
});

test('alternate DASH fixture changes select the Android phone validation lane', () => {
  const config = JSON.parse(read('.github/release.json'));
  const path = 'apps/windows/YourTube.Playback.NativeValidation/Fixtures/video-90p.mp4';
  assert.ok(config.platforms.android.inputs.includes(path));
  assert.ok(!config.platforms['android-tv'].inputs.includes(path));
});

test('Android TV has its own release input lane and notes label', () => {
 const config = JSON.parse(read('.github/release.json'));
 const tv = config.platforms['android-tv'];
 assert.equal(tv?.label, 'Android TV');
 assert.notEqual(tv.path, config.platforms.android.path);
 assert.notEqual(tv.prepare, config.platforms.android.prepare);
 assert.ok(tv.inputs.includes('apps/android-tv/'));
 assert.ok(tv.inputs.includes('apps/android/gradlew'));
 assert.ok(tv.inputs.includes('apps/android/gradle/wrapper/'));
 assert.ok(tv.inputs.includes('apps/android/app/src/main/res/drawable-nodpi/tuber_root_cellar.png'));
 for (const path of ['apps/android/gradlew','apps/android/gradle/wrapper/',
  'apps/android/app/src/main/res/drawable-nodpi/tuber_root_cellar.png']) {
  assert.ok(config.platforms.android.inputs.includes(path), `${path} must also select phone at TV's match length`);
 }
 assert.ok(!config.ignoredInputs.includes('apps/android-tv/'));
 assert.ok(!config.platforms.android.inputs.includes('apps/android-tv/'));
 assert.equal(config.androidOnlyTagSuffix, '-android');
 assert.ok(!Object.hasOwn(config, 'androidTvOnlyTagSuffix'), 'published Android phone clients must be able to read a TV-only Latest index');
});

test('native Windows release must verify an in-place legacy upgrade and not package a stale target', () => {
  const build=read('scripts/build-windows-release.ps1');
  const pack=read('scripts/build-windows.ps1');
  const smoke=read('scripts/test-windows-native.ps1');
  assert.match(build,/test-windows-native\.ps1[^\n]+-PreviousInstallerPath[^\n]+-PreviousInstallerSha256/);
  const calls=[...build.matchAll(/test-windows-native\.ps1[^\n]*\n\s*if \(\$LASTEXITCODE -ne 0\) \{ throw /g)];
  assert.equal(calls.length,2,'both native smoke failures stop the build before enrichment');
  assert.doesNotMatch(pack,/\[IO\.File\]::Copy\([^\n]+YourTube\.exe/);
  assert.match(smoke,/Invoke-BoundedProcess \$previousInstaller[^\n]+'install-legacy'[\s\S]+Invoke-BoundedProcess \$installer[^\n]+'install'/);
  assert.match(smoke,/Tuber shortcut targets the isolated installation/);
  assert.match(smoke,/Legacy shortcut was not renamed and retargeted/);
  assert.match(smoke,/foreach \(\$folder in @\('DesktopDirectory', 'Programs'\)\)[\s\S]+Legacy installer did not create exactly one managed shortcut in/);
});

test('native startup failures emit opt-in, pre-authentication diagnostics to smoke stderr', () => {
  const smoke = read('scripts/test-windows-native.ps1');
  const program = read('apps/windows/YourTube.App/Program.cs');
  const shell = read('apps/windows/YourTube.App/MainWindow.cs');
  assert.match(smoke,/\$env:TUBER_STARTUP_DIAGNOSTICS = '1'[\s\S]+-RedirectStandardError \(Join-Path \$evidence 'app-stderr.txt'\)[\s\S]+finally \{ \$env:TUBER_STARTUP_DIAGNOSTICS = \$previousDiagnostics \}/);
  assert.match(program,/catch \(Exception error\)[\s\S]+StartupDiagnostics\.Failure\(error\);\s+throw;/);
  assert.match(shell,/StartupDiagnostics\.Step\("shell XAML"\);\s+root = \(Grid\)XamlReader\.Load/);
  assert.match(shell,/StartupDiagnostics\.Step\("appearance"\);\s+InitializeAppearance\(\);/);
});

test('failed Windows native smoke prevents release preparation in PowerShell', {skip:!process.env.PWSH}, () => {
  const dir=mkdtempSync(join(tmpdir(),'tuber-windows-smoke-'));
  try {
    mkdirSync(join(dir,'scripts'));
    mkdirSync(join(dir,'releases'));
    const put=(path,text)=>writeFileSync(join(dir,path),text);
    put('scripts/build-windows-release.ps1',read('scripts/build-windows-release.ps1'));
    put('scripts/test-packaging.ps1','exit 0\n');
    put('scripts/build-windows.ps1','exit 0\n');
    put('scripts/test-windows-native.ps1',`param($InstallerPath,$EvidenceDirectory,$PreviousInstallerPath,$PreviousInstallerSha256)
if ($PreviousInstallerPath) { Add-Content calls.log upgrade; exit [int]$env:UPGRADE_EXIT }
Add-Content calls.log fresh; exit [int]$env:FRESH_EXIT
`);
    put('releases/yourtube-windows.json','{"installer":{"name":"Tuber-0.1.116-win-x64-Setup.exe"}}');
    put('run.ps1',`function dotnet { $global:LASTEXITCODE = 0 }
function node { if ($args -contains '--enrich') { Add-Content calls.log enrich }; $global:LASTEXITCODE = 0 }
function Invoke-WebRequest { param($Uri,$OutFile,$TimeoutSec); Set-Content -LiteralPath $OutFile fixture }
./scripts/build-windows-release.ps1
`);
    for(const [fresh,upgrade,expected] of [[1,0,['fresh']],[0,1,['fresh','upgrade']],[0,0,['fresh','upgrade','enrich']]]) {
      const log=join(dir,'calls.log');
      if(existsSync(log)) rmSync(log);
      const result=spawnSync(process.env.PWSH,['-NoProfile','-File','run.ps1'],{cwd:dir,encoding:'utf8',env:{...process.env,
        DOTNET_SYSTEM_GLOBALIZATION_INVARIANT:'1',RUNNER_TEMP:dir,RELEASE_ARTIFACT_DIR:join(dir,'releases'),FRESH_EXIT:String(fresh),UPGRADE_EXIT:String(upgrade)}});
      assert.equal(result.status,fresh||upgrade, result.stderr);
      assert.deepEqual(readFileSync(log,'utf8').trim().split(/\r?\n/),expected);
    }
  } finally { rmSync(dir,{recursive:true,force:true}); }
});
