import test from 'node:test';
import assert from 'node:assert/strict';
import { selectsWindows, validateManifest, releaseAssets, sha256, verifyPublishedInventory } from '../scripts/release-tools.mjs';
import { execFileSync } from 'node:child_process';
import { mkdirSync, mkdtempSync, readdirSync, writeFileSync, rmSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { fileURLToPath } from 'node:url';

test('native sources and packaging select Windows; docs/mockups/control-plane do not', () => {
  assert.equal(selectsWindows(['apps/windows/YourTube.Core/YouTubeClient.cs']), true);
  assert.equal(selectsWindows(['scripts/build-windows.ps1']), true);
  assert.equal(selectsWindows(['scripts/test-windows-native.ps1']), true);
  assert.equal(selectsWindows(['.github/workflows/ci.yml']), true);
  assert.equal(selectsWindows(['.github/workflows/live-playback.yml']), false);
  assert.equal(selectsWindows(['.github/workflows/windows-fixtures.yml']), false);
  assert.equal(selectsWindows(['global.json']), true);
  assert.equal(selectsWindows(['README.md', 'docs/GOOGLE-AUTH.md', 'mockups/foo.html', 'scripts/current-downloads.mjs', 'tests/release-tools.test.mjs']), false);
  assert.equal(selectsWindows(['unknown-build-input']), true);
});

test('Git diff selects Windows only when fixture changes include a shipping input', () => {
 const dir=mkdtempSync(join(tmpdir(),'yourtube-fixture-selection-'));
 const git=(...args)=>execFileSync('git',args,{cwd:dir,encoding:'utf8'}).trim();
 try {
  git('init','--initial-branch=main'); git('config','user.email','test@example.invalid'); git('config','user.name','Fixture');
  git('commit','--allow-empty','-m','published baseline'); const base=git('rev-parse','HEAD');
  for (const path of ['apps/windows/YourTube.Playback.NativeValidation/Fixtures/video.mp4', 'apps/windows/YourTube.Settings.NativeValidation/Program.cs', 'scripts/test-windows-playback.ps1', 'scripts/test-windows-settings.ps1']) {
   mkdirSync(join(dir,path,'..'),{recursive:true}); writeFileSync(join(dir,path),'fixture');
  }
  git('add','.'); git('commit','-m','fixtures only');
  const paths=()=>git('diff','--name-only','--no-renames',`${base}..HEAD`).split(/\r?\n/);
  assert.equal(selectsWindows(paths()),false);
  mkdirSync(join(dir,'apps/windows/YourTube.App')); writeFileSync(join(dir,'apps/windows/YourTube.App/WindowsUpdatesPanel.cs'),'shipping');
  git('add','.'); git('commit','-m','shipping panel');
  assert.equal(selectsWindows(paths()),true);
 } finally { rmSync(dir,{recursive:true,force:true}); }
});

test('real Git publication baseline keeps docs/table changes from rebuilding native binaries',()=>{
 const dir=mkdtempSync(join(tmpdir(),'yourtube-selection-'));
 const git=(...args)=>execFileSync('git',args,{cwd:dir,encoding:'utf8'}).trim();
 try {
  git('init','--initial-branch=main');git('config','user.email','test@example.invalid');git('config','user.name','Fixture');
  writeFileSync(join(dir,'README.md'),'initial');git('add','.');git('commit','-m','baseline');const base=git('rev-parse','HEAD');
  writeFileSync(join(dir,'README.md'),'table refresh');
  mkdirSync(join(dir,'scripts'));
  writeFileSync(join(dir,'scripts/release-changelog.mjs'),'// control-plane producer');
  git('add','.');git('commit','-m','docs and release producer');
  const paths=git('diff','--name-only','--no-renames',`${base}..HEAD`).split('\n');
  assert.equal(selectsWindows(paths),false);
  assert.equal(selectsWindows(['scripts/current-downloads.mjs','scripts/download-table.mjs','scripts/publication.mjs']),false);
 }finally{rmSync(dir,{recursive:true,force:true});}
});

test('real Git publication baseline excludes Android-only inputs from Windows', () => {
 const dir=mkdtempSync(join(tmpdir(),'yourtube-android-selection-'));
 const git=(...args)=>execFileSync('git',args,{cwd:dir,encoding:'utf8'}).trim();
 const commitInput=(path)=>{
  mkdirSync(join(dir,path,'..'),{recursive:true}); writeFileSync(join(dir,path),'input');
  git('add',path); git('commit','-m',path);
 };
 try {
  git('init','--initial-branch=main'); git('config','user.email','test@example.invalid'); git('config','user.name','Fixture');
  git('commit','--allow-empty','-m','published baseline'); const base=git('rev-parse','HEAD');
  const paths=()=>git('diff','--name-only','--no-renames',`${base}..HEAD`).split('\n');
  commitInput('apps/android/app/src/main/AndroidManifest.xml');
  assert.equal(selectsWindows(paths()),false);
  commitInput('apps/windows/YourTube.App/MainWindow.cs');
  assert.equal(selectsWindows(paths()),true);
 } finally { rmSync(dir,{recursive:true,force:true}); }
});

const valid = () => ({schemaVersion:1, platform:'windows', packageId:'YourTubeWindows', channel:'win-x64', version:'0.1.1', tag:'v0.1.1', sourceSha:'a'.repeat(40), assets:[{name:'YourTubeWindows-win-x64-Setup.exe',sha256:sha256(Buffer.from('setup'))},{name:'YourTubeWindows-0.1.1-win-x64-full.nupkg',sha256:sha256(Buffer.from('package'))},{name:'releases.win-x64.json',sha256:sha256(Buffer.from('feed'))}]});

test('only exact canonical complete publication manifests are trusted', () => {
  assert.equal(validateManifest(valid()).version, '0.1.1');
  for (const change of [m=>m.sourceSha='abc',m=>m.tag='v0.1.2',m=>m.version='00.1.1',m=>m.platform='android',m=>m.packageId='MusicWindows',m=>m.assets.pop(),m=>m.assets.push(m.assets[0]),m=>m.assets[0].name='../setup.exe',m=>m.assets[0].sha256='bad']) {
    const manifest=valid(); change(manifest); assert.throws(()=>validateManifest(manifest));
  }
});

test('historical Windows manifests retain their original installer aliases', () => {
 const manifest=valid();
 manifest.installer={...manifest.assets[0],name:'YourTubeWindows-0.1.1-win-x64-Setup.exe'};
 assert.equal(validateManifest(manifest).installer.name,manifest.installer.name);
 manifest.installer={...manifest.assets[0],name:'Tuber-0.1.1-win-x64-Setup.exe'};
 manifest.fullPackage={...manifest.assets[1],name:'Tuber-0.1.1-win-x64-full.nupkg'};
 assert.equal(validateManifest(manifest,{requireVersionedInstaller:true}).packageId,'YourTubeWindows');
 assert.deepEqual(releaseAssets(manifest).map(asset=>asset.name), [...manifest.assets.map(a=>a.name),manifest.installer.name,manifest.fullPackage.name]);
 const invalid=structuredClone(manifest); invalid.fullPackage.sha256='a'.repeat(64);
 assert.throws(()=>validateManifest(invalid));
 delete invalid.fullPackage;
 assert.throws(()=>validateManifest(invalid));
});

test('shared release preparation stages only the current Windows installer inventory', () => {
 const dir=mkdtempSync(join(tmpdir(),'tuber-release-preparation-'));
 const stage=join(dir,'stage'), output=join(dir,'output');
 mkdirSync(stage); mkdirSync(output);
 const manifest=valid();
 const [legacySetup]=manifest.assets.splice(0,1);
 manifest.installer={...legacySetup,name:'Tuber-windows-x64-0.1.1.exe'};
 manifest.changelog={schema:1,platform:'windows',head:{version:manifest.version,sha:manifest.sourceSha}};
 const sourceScript=new URL('../scripts/prepare-windows-release.mjs',import.meta.url);
 const prepare=()=>execFileSync(process.execPath,[fileURLToPath(sourceScript),stage,output,manifest.version,manifest.sourceSha,manifest.tag],{encoding:'utf8',stdio:['ignore','pipe','pipe']});
 try {
  const bytes=['package','feed','setup'];
  releaseAssets(manifest).forEach(({name,sha256:digest},i)=>{
   writeFileSync(join(stage,name),bytes[i]);
   writeFileSync(join(stage,name+'.sha256'),`${digest}  ${name}\n`);
  });
  writeFileSync(join(stage,'yourtube-windows.json'),JSON.stringify(manifest));
  assert.deepEqual(JSON.parse(prepare()),{download:manifest.installer.name,checksum:manifest.installer.name+'.sha256'});
  assert.deepEqual(readdirSync(output).sort(),['yourtube-windows.json',...releaseAssets(manifest).flatMap(a=>[a.name,a.name+'.sha256'])].sort());
  for(const retired of [legacySetup.name,'Tuber-0.1.1-win-x64-Setup.exe','Tuber-0.1.1-win-x64-full.nupkg.sha256']) {
   writeFileSync(join(stage,retired),'retired alias');
   assert.throws(prepare,/Unexpected Windows staged asset/);
   rmSync(join(stage,retired));
  }
  const historical={...manifest,assets:valid().assets,installer:{...legacySetup,name:'Tuber-0.1.1-win-x64-Setup.exe'},fullPackage:{...manifest.assets[0],name:'Tuber-0.1.1-win-x64-full.nupkg'}};
  writeFileSync(join(stage,'yourtube-windows.json'),JSON.stringify(historical));
  assert.throws(prepare,/Invalid or missing versioned Windows installer/);
  writeFileSync(join(stage,'yourtube-windows.json'),JSON.stringify(manifest));
  writeFileSync(join(stage,manifest.assets[0].name),'wrong bytes');
  assert.throws(prepare,/digest mismatch/);
 } finally { rmSync(dir,{recursive:true,force:true}); }
});

test('publication requires real digests and every advertised checksum sidecar',()=>{
 const manifest=valid();
 const prefix='https://github.com/everyonesoftware/yourtube/releases/download/v0.1.1/';
 const release={assets:manifest.assets.flatMap(a=>[{name:a.name,browser_download_url:prefix+a.name,size:100,digest:'sha256:'+a.sha256},{name:a.name+'.sha256',browser_download_url:prefix+a.name+'.sha256',size:100}])};
 assert.equal(verifyPublishedInventory(manifest,release),true);
 const nullDigest=structuredClone(release);nullDigest.assets[0].digest=null;
 assert.throws(()=>verifyPublishedInventory(manifest,nullDigest));
 const missingChecksum=structuredClone(release);missingChecksum.assets.splice(1,1);
 assert.throws(()=>verifyPublishedInventory(manifest,missingChecksum));
 const wrongOrigin=structuredClone(release);wrongOrigin.assets[0].browser_download_url='https://attacker.invalid/setup';
 assert.throws(()=>verifyPublishedInventory(manifest,wrongOrigin));
});

test('published Windows inventory rejects mixed installer formats but allows sibling assets',()=>{
 for(const [installer,branded] of [[null,false],['YourTubeWindows-0.1.1-win-x64-Setup.exe',false],['Tuber-0.1.1-win-x64-Setup.exe',true],['Tuber-windows-x64-0.1.1.exe',false]]) {
  const manifest=valid();
  if(installer) manifest.installer={...manifest.assets[0],name:installer};
  if(branded) manifest.fullPackage={...manifest.assets[1],name:'Tuber-0.1.1-win-x64-full.nupkg'};
  if(installer?.startsWith('Tuber-windows-')) manifest.assets.shift();
  const asset=(name,digest)=>({name,browser_download_url:`https://github.com/everyonesoftware/tuber/releases/download/${manifest.tag}/${name}`,size:100,digest:'sha256:'+digest});
  const release={assets:releaseAssets(manifest).flatMap(a=>[asset(a.name,a.sha256),asset(a.name+'.sha256',a.sha256)])};
  for(const name of ['Tuber-0.1.1.apk','Tuber-0.1.1.apk.sha256','release-index.json']) release.assets.push(asset(name,'0'.repeat(64)));
  assert.equal(verifyPublishedInventory(validateManifest(manifest),release),true);
  const stray=installer?.startsWith('Tuber-windows-')?'Tuber-0.1.1-win-x64-Setup.exe':'Tuber-windows-x64-0.1.1.exe.sha256';
  release.assets.push(asset(stray,manifest.assets[0].sha256));
  assert.throws(()=>verifyPublishedInventory(manifest,release),/Unexpected published Windows asset/);
 }
});
