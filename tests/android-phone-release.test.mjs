import test from 'node:test';
import assert from 'node:assert/strict';
import { execFileSync, spawnSync } from 'node:child_process';
import { existsSync, mkdirSync, mkdtempSync, readdirSync, readFileSync, rmSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { basename, join } from 'node:path';
import { fileURLToPath } from 'node:url';
import { sha256 } from '../scripts/release-tools.mjs';

const version = '0.1.42', sourceSha = 'a'.repeat(40);
const legacy = `Tuber-${version}.apk`, publicApk = `Tuber-android-${version}.apk`;
const signer = 'a33a5795b34a59d9c7df53f787c2c112508cd7c81d5be78392a9e6a247ab21ee';
const packageId = 'com.everyonesoftware.yourtube';
const build = {platform:'android',packageId,version,versionCode:42,sourceSha,signed:true,signerSha256:signer};
const baselineBytes = Buffer.from([0x50,0x4b,0x03,0x04,0,0xff]);
const sidecar = (name, bytes) => `${sha256(bytes)}  ${name}\n`;
const prepare = fileURLToPath(new URL('../scripts/prepare-android-release.mjs',import.meta.url));
const buildScript = fileURLToPath(new URL('../scripts/build-android.sh',import.meta.url));
const legacyBaseline = fileURLToPath(new URL('../scripts/legacy-release-baseline.mjs',import.meta.url));
const legacyPublisher = fileURLToPath(new URL('../scripts/publish-android-release.mjs',import.meta.url));

function stageFixture(t) {
 const root = mkdtempSync(join(tmpdir(),'tuber-phone-stage-'));
 t.after(()=>rmSync(root,{recursive:true,force:true}));
 const input = join(root,'input'), target = join(root,'target'), preload = join(root,'sdk.cjs');
 mkdirSync(input); mkdirSync(target);
 const put = (name,data) => writeFileSync(join(input,name),data);
 put('build.json',JSON.stringify(build));
 put(publicApk,baselineBytes); put(`${publicApk}.sha256`,sidecar(publicApk,baselineBytes));
 writeFileSync(preload,`
const {basename}=require('node:path'), {readFileSync}=require('node:fs');
require('node:child_process').execFileSync=(command,args)=>{
  if(command==='git' && args.join(' ')==='rev-parse --verify HEAD') return '${sourceSha}\\n';
  if(command==='gh') throw new Error('Reached legacy GitHub preflight');
  const input=args.at(-1);
  if (!readFileSync(input).equals(Buffer.from([0x50,0x4b,0x03,0x04,0,0xff]))) throw new Error('SDK saw unverified bytes');
  if (/^aapt(?:\\.exe)?$/.test(basename(command))) {
    if (args.slice(0,-1).join(' ')!=='dump badging') throw new Error('Unexpected badging args');
    return \`package: name='\${process.env.FIXTURE_PACKAGE ?? '${packageId}'}' versionCode='42' versionName='${version}' trailing\\n\`;
  }
  if (basename(command)==='apksigner' || basename(command)==='java.exe') {
    if (args.slice(-4,-1).join(' ')!=='verify --verbose --print-certs') throw new Error('Unexpected signature args');
    return \`Signer #1 certificate SHA-256 digest: \${process.env.FIXTURE_SIGNER ?? '${signer}'}\\n\`;
  }
  throw new Error('Unexpected SDK invocation: '+command);
};
require('node:module').syncBuiltinESMExports();
`);
 const invoke = (args,env) => spawnSync(process.execPath,['--require',preload,...args],
   {cwd:root,encoding:'utf8',env:{...process.env,ANDROID_HOME:join(root,'sdk'),...env}});
 const run = (env={}) => invoke([prepare,input,target,version,sourceSha,`v${version}-android`],env);
 const runLegacy = () => invoke([legacyPublisher,input],{GITHUB_SHA:sourceSha,GITHUB_RUN_NUMBER:'42'});
 return {input,target,put,run,runLegacy};
}

test('production phone prepare stages only the new APK and returns its index names', t => {
 const f = stageFixture(t);
 const result = f.run();
 assert.equal(result.status,0,result.stderr);
 assert.deepEqual(JSON.parse(result.stdout),{download:publicApk,checksum:`${publicApk}.sha256`});
 assert.deepEqual(readdirSync(f.target).sort(),[publicApk,`${publicApk}.sha256`,'build.json'].sort());
 const bytes = readFileSync(join(f.target,publicApk));
 assert.deepEqual(bytes,baselineBytes);
 assert.equal(readFileSync(join(f.target,`${publicApk}.sha256`),'utf8'),sidecar(publicApk,bytes));
 assert.deepEqual(JSON.parse(readFileSync(join(f.target,'build.json'),'utf8')),build);
});

test('production phone prepare fails closed on incomplete, mixed, or unverified inventories', async t => {
 for(const [name,message,change] of [
  ['old inventory',/exactly/,f=>{for(const name of [publicApk,`${publicApk}.sha256`]) rmSync(join(f.input,name)); f.put(legacy,baselineBytes); f.put(`${legacy}.sha256`,sidecar(legacy,baselineBytes));}],
  ['mixed inventory',/exactly/,f=>{f.put(legacy,baselineBytes); f.put(`${legacy}.sha256`,sidecar(legacy,baselineBytes));}],
  ['missing checksum',/exactly/,f=>{rmSync(join(f.input,`${publicApk}.sha256`));}],
  ['extra asset',/exactly/,f=>{f.put('extra.apk','extra');}],
  ['checksum mismatches bytes',/checksum sidecar mismatch/,f=>{f.put(publicApk,Buffer.alloc(baselineBytes.length,1));}],
  ['public sidecar has legacy filename',/checksum sidecar mismatch/,f=>{f.put(`${publicApk}.sha256`,sidecar(legacy,baselineBytes));}],
  ['build source mismatch',/manifest identity/,f=>{f.put('build.json',JSON.stringify({...build,sourceSha:'b'.repeat(40)}));}],
  ['package mismatch',/APK identity/,()=>({FIXTURE_PACKAGE:'com.example.other'})],
  ['signer mismatch',/APK signer/,()=>({FIXTURE_SIGNER:'b'.repeat(64)})],
 ]) await t.test(name,sub=>{
  const f = stageFixture(sub), result = f.run(change(f));
  assert.notEqual(result.status,0);
  assert.match(result.stderr,message);
  assert.equal(result.stdout,'');
  assert.deepEqual(readdirSync(f.target),[]);
 });
});

test('production phone prepare never overwrites existing staged bytes', t => {
 const f = stageFixture(t), occupied = join(f.target,publicApk);
 writeFileSync(occupied,'already staged');
 const result = f.run();
 assert.notEqual(result.status,0);
 assert.match(result.stderr,/EEXIST|already exists/);
 assert.deepEqual(readdirSync(f.target),[basename(occupied)]);
 assert.equal(readFileSync(occupied,'utf8'),'already staged');
});

test('historical standalone publisher accepts only the historical staging inventory', t => {
 const f = stageFixture(t);
 const current = f.runLegacy();
 assert.notEqual(current.status,0);
 assert.match(current.stderr,/Expected exactly the signed Android APK, checksum, and build.json/);
 assert.doesNotMatch(current.stderr,/Reached legacy GitHub preflight/);
 for(const name of [publicApk,`${publicApk}.sha256`]) rmSync(join(f.input,name));
 f.put(legacy,baselineBytes); f.put(`${legacy}.sha256`,sidecar(legacy,baselineBytes));
 const historical = f.runLegacy();
 assert.notEqual(historical.status,0);
 assert.match(historical.stderr,/Reached legacy GitHub preflight/);
});

test('phone packaging signs once, runs smoke, and produces only the platform-qualified APK', t => {
 const cwd = mkdtempSync(join(tmpdir(),'tuber-phone-build-'));
 t.after(()=>rmSync(cwd,{recursive:true,force:true}));
 const sdk = join(cwd,'ignored/sdk'), tools = join(sdk,'build-tools/36.0.0');
 for(const dir of [tools,join(cwd,'apps/android'),join(cwd,'scripts')]) mkdirSync(dir,{recursive:true});
 const sh = (name,body) => writeFileSync(name,`#!/usr/bin/env bash\nset -eu\n${body}\n`,{mode:0o755});
 const noSecrets = '[[ -z ${RELEASE_KEYSTORE_BASE64:-} && -z ${RELEASE_KEYSTORE_PASSWORD:-} && -z ${RELEASE_KEY_ALIAS:-} && -z ${RELEASE_KEY_PASSWORD:-} ]]';
 writeFileSync(join(cwd,'.gitignore'),'/ignored/\n/artifacts/\n/apps/android/app/build/\n');
 sh(join(cwd,'apps/android/gradlew'),`${noSecrets}
dir=apps/android/app/build/outputs/apk/release
mkdir -p "$dir"
printf 'unsigned fixture' > "$dir/app-release-unsigned.apk"`);
 sh(join(tools,'aapt'),`printf "%s\\n" "package: name='${packageId}' versionCode='1' versionName='0.1.1' trailing"`);
 sh(join(tools,'apksigner'),String.raw`
case "$*" in
 'verify apps/'*) printf 'DOES NOT VERIFY\nERROR: Missing META-INF/MANIFEST.MF\n'; exit 1;;
 'verify --verbose --print-certs '*) printf '%s\n' 'Signer #1 certificate SHA-256 digest: ${signer}';;
 'sign '*)
   [[ ! -e ignored/signed-once ]]
   touch ignored/signed-once
   while [[ $1 != --out ]]; do shift; done
   [[ $(< "$3") == 'unsigned fixture' ]]
   printf 'signed fixture\r\n\000\377' > "$2";;
 *) exit 99;;
esac`);
 const signedBytes = Buffer.concat([Buffer.from('signed fixture\r\n'),Buffer.from([0,0xff])]);
 sh(join(cwd,'scripts/test-android-native.sh'),`${noSecrets}
[[ -f "$1" && ! -e artifacts/android-ci ]]
printf 'Smoke reached\\n'
exit "$FIXTURE_SMOKE_STATUS"`);
 const git = (...args) => execFileSync('git',args,{cwd,encoding:'utf8'}).trim();
 git('init','--initial-branch=main');
 git('config','core.autocrlf','false');
 git('add','.');
 git('-c','user.name=Fixture','-c','user.email=fixture@example.invalid','commit','-m','build fixture');
 const head = git('rev-parse','HEAD');
 const run = (status,signed=true) => spawnSync('bash',[buildScript],{cwd,encoding:'utf8',env:{...process.env,
  ANDROID_HOME:sdk.replaceAll('\\','/'),RUNNER_TEMP:join(cwd,'ignored').replaceAll('\\','/'),GITHUB_SHA:head,
  GITHUB_EVENT_NAME:'push',GITHUB_REPOSITORY:'everyonesoftware/tuber',GITHUB_REF:'refs/heads/main',RELEASE_VERSION:'0.1.1',
  RELEASE_ARTIFACT_DIR:'artifacts/android-ci',RELEASE_SIGNING_ENABLED:String(signed),FIXTURE_SMOKE_STATUS:String(status),
  RELEASE_KEYSTORE_BASE64:'ZGlzcG9zYWJsZS1maXh0dXJl',RELEASE_KEYSTORE_PASSWORD:'fixture',RELEASE_KEY_ALIAS:'fixture',RELEASE_KEY_PASSWORD:'fixture'}});
 const target = join(cwd,'artifacts/android-ci');
 const failed = run(71);
 assert.equal(failed.status,71,failed.stderr);
 assert.match(failed.stdout,/Smoke reached/);
 assert.equal(existsSync(target),false);
 rmSync(join(cwd,'ignored/signed-once'));
 const passed = run(0), apk = 'Tuber-android-0.1.1.apk';
 assert.equal(passed.status,0,passed.stderr);
 assert.match(passed.stdout,/Smoke reached/);
 assert.deepEqual(readdirSync(target).sort(),[apk,`${apk}.sha256`,'build.json'].sort());
 assert.deepEqual(readFileSync(join(target,apk)),signedBytes);
 assert.equal(readFileSync(join(target,`${apk}.sha256`),'utf8'),sidecar(apk,signedBytes));
 assert.deepEqual(JSON.parse(readFileSync(join(target,'build.json'),'utf8')),{...build,version:'0.1.1',versionCode:1,sourceSha:head});
 rmSync(target,{recursive:true});
 const unsigned = run(0,false);
 assert.equal(unsigned.status,0,unsigned.stderr);
 assert.doesNotMatch(unsigned.stdout,/Smoke reached/);
 assert.deepEqual(readdirSync(target).sort(),['Tuber-0.1.1-unsigned.apk','Tuber-0.1.1-unsigned.apk.sha256','build.json'].sort());
});

test('phone baseline reader verifies historical filenames and the new exact inventory', async t => {
 const tag = `v${version}-android`, yourTube = `YourTube-${version}.apk`;
 const filesFor = (...names) => Object.fromEntries([['build.json',JSON.stringify(build)],
  ...names.flatMap(name=>[[name,'fixture'],[`${name}.sha256`,sidecar(name,'fixture')]])]);
 const root = mkdtempSync(join(tmpdir(),'tuber-phone-baseline-'));
 t.after(()=>rmSync(root,{recursive:true,force:true}));
 const preload = join(root,'gh.cjs');
 writeFileSync(preload,`
const {writeFileSync}=require('node:fs'), {join}=require('node:path'), {createHash}=require('node:crypto');
const files=JSON.parse(process.env.FIXTURE_RELEASE);
require('node:child_process').execFileSync=(command,args)=>{
 if(command!=='gh') throw new Error('Unexpected command');
 const [kind,endpoint]=args, api='repos/everyonesoftware/tuber/', tag='${tag}';
 if(kind==='api' && endpoint===api+'releases?per_page=100&page=1') return JSON.stringify([{id:42,tag_name:tag,draft:false,prerelease:false}]);
 if(kind==='api' && endpoint===api+'releases/42/assets?per_page=100&page=1') return JSON.stringify(Object.entries(files).map(([name,bytes],i)=>({
  name, size:Buffer.byteLength(bytes), id:i+1, state:'uploaded',
  browser_download_url:'https://github.com/everyonesoftware/tuber/releases/download/'+tag+'/'+name,
  digest:'sha256:'+createHash('sha256').update(bytes).digest('hex')
 })));
 if(kind==='api' && endpoint===api+'git/ref/tags/'+tag) return JSON.stringify({object:{type:'commit',sha:'${sourceSha}'}});
 if(kind==='release' && args[1]==='download' && args[2]===tag && args[5]==='--pattern' && args[7]==='--dir' && Object.hasOwn(files,args[6])) {
  writeFileSync(join(args[8],args[6]),files[args[6]]); return '';
 }
 throw new Error('Unexpected gh request: '+args.join(' '));
};
require('node:module').syncBuiltinESMExports();
`);
 const run = files => spawnSync(process.execPath,['--require',preload,legacyBaseline,'android'],
  {cwd:root,encoding:'utf8',env:{...process.env,FIXTURE_RELEASE:JSON.stringify(files)}});
 for(const name of [yourTube,legacy,publicApk]) await t.test(name,()=>{
  const result = run({...filesFor(name),'release-index.json':'separate attachment'});
  assert.equal(result.status,0,result.stderr);
  assert.deepEqual(JSON.parse(result.stdout),{version,sourceSha,tag,download:name,checksum:`${name}.sha256`});
 });
 for(const [description,mutate,error] of [
  ['missing public checksum',files=>{delete files[`${publicApk}.sha256`];},/inventory/],
  ['extra historical pair',files=>Object.assign(files,filesFor(yourTube)),/inventory/],
  ['extra Tuber pair',files=>Object.assign(files,filesFor(legacy)),/inventory/],
  ['public checksum names the legacy APK',files=>{files[`${publicApk}.sha256`]=sidecar(legacy,'fixture');},/checksum content mismatch/],
 ]) await t.test(description,()=>{
  const files = filesFor(publicApk); mutate(files);
  const result = run(files);
  assert.notEqual(result.status,0);
  assert.match(result.stderr,error);
  assert.equal(result.stdout,'');
 });
});
