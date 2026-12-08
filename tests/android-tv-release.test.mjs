import assert from 'node:assert/strict';
import { execFileSync, spawnSync } from 'node:child_process';
import { createHash } from 'node:crypto';
import { existsSync, linkSync, mkdirSync, mkdtempSync, readdirSync, readFileSync, rmSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { fileURLToPath, pathToFileURL } from 'node:url';
import test from 'node:test';

const path = name => fileURLToPath(new URL(`../scripts/${name}`, import.meta.url));
const signer = 'a33a5795b34a59d9c7df53f787c2c112508cd7c81d5be78392a9e6a247ab21ee';
const platform = 'android-tv', packageId = 'com.everyonesoftware.tuber.tv';
const version = '0.1.2', apkName = `Tuber-android-tv-${version}.apk`, checksum = `${apkName}.sha256`;
const digest = bytes => createHash('sha256').update(bytes).digest('hex');

function fixture(t) {
  const dir = mkdtempSync(join(tmpdir(), 'tuber-tv-release-'));
  t.after(() => rmSync(dir, {recursive:true, force:true}));
  const cwd = join(dir, 'source');
  mkdirSync(join(cwd,'apps/android'), {recursive:true});
  const git = (...args) => execFileSync('git', args, {cwd, encoding:'utf8'}).trim();
  git('init','--initial-branch=main');
  git('config','core.autocrlf','false');
  git('config','user.email','fixture@example.invalid');
  git('config','user.name','Fixture');
  writeFileSync(join(cwd,'apps/android/gradlew'), [
    '#!/usr/bin/env bash',
    '[[ -z ${RELEASE_KEYSTORE_BASE64:-} && -z ${RELEASE_KEYSTORE_PASSWORD:-} && -z ${RELEASE_KEY_ALIAS:-} && -z ${RELEASE_KEY_PASSWORD:-} ]] || exit 74',
    'printf "Gradle reached: %s\\n" "$*"', 'exit 73', '',
  ].join('\n'));
  git('add','apps/android/gradlew'); git('commit','-m','first'); git('commit','--allow-empty','-m','second');
  const sourceSha = git('rev-parse','HEAD');
  return {dir,cwd,sourceSha,git};
}

test('TV packaging checks trust, full Git version, and exact signed checkout before Gradle', t => {
  const {cwd,sourceSha} = fixture(t);
  const safe = {RELEASE_VERSION:version, RELEASE_ARTIFACT_DIR:'artifacts/android-tv-ci', RELEASE_SIGNING_ENABLED:'false',
    GITHUB_SHA:sourceSha, GITHUB_EVENT_NAME:'push', GITHUB_REPOSITORY:'everyonesoftware/tuber', GITHUB_REF:'refs/heads/main',
    RELEASE_KEYSTORE_BASE64:'disposable-fixture', RELEASE_KEYSTORE_PASSWORD:'disposable-fixture',
    RELEASE_KEY_ALIAS:'disposable-fixture', RELEASE_KEY_PASSWORD:'disposable-fixture'};
  const run = (override) => spawnSync('bash', [path('build-android-tv.sh')], {cwd, env:{...process.env,...safe,...override}, encoding:'utf8'});
  for (const [override,error] of [
    [{RELEASE_SIGNING_ENABLED:'true',GITHUB_EVENT_NAME:'pull_request'}, /trusted Tuber main/],
    [{RELEASE_SIGNING_ENABLED:'true',GITHUB_REF:'refs/heads/feature'}, /trusted Tuber main/],
    [{RELEASE_SIGNING_ENABLED:'true',GITHUB_REPOSITORY:'fork/tuber'}, /trusted Tuber main/],
    [{RELEASE_SIGNING_ENABLED:'true',RELEASE_KEY_ALIAS:''}, /Missing.*RELEASE_KEY_ALIAS/],
    [{RELEASE_VERSION:'0.1.01'}, /Invalid Android TV build version/],
    [{RELEASE_VERSION:'0.1.1'}, /full Git commit count/],
    [{GITHUB_SHA:'f'.repeat(40)}, /workflow SHA/],
    [{RELEASE_ARTIFACT_DIR:'artifacts/android-ci'}, /staging path/],
  ]) {
    const result = run(override);
    assert.match(result.stderr,error);
    assert.equal(result.status,1);
    assert.doesNotMatch(result.stdout,/Gradle reached/);
  }
  writeFileSync(join(cwd,'untracked'),'dirty');
  const dirty = run({RELEASE_SIGNING_ENABLED:'true'});
  assert.match(dirty.stderr,/exact, clean workflow checkout/);
  assert.equal(dirty.status,1);
  rmSync(join(cwd,'untracked'));
  const exact = run({});
  assert.equal(exact.status,73,exact.stderr);
  assert.match(exact.stdout,/Gradle reached: -p apps\/android-tv -PtuberTvBuildVersion=0\.1\.2/);
  assert.equal(existsSync(join(cwd,'artifacts/android-tv-ci')),false);
});

function prepareFixture(t) {
  const f = fixture(t);
  const {cwd,dir,sourceSha} = f;
  const input = join(dir,'input'), target = join(dir,'target');
  mkdirSync(input); mkdirSync(target);
  const bytes = 'APK fixture; real SDK tooling is tested separately';
  const sidecar = `${digest(bytes)}  ${apkName}\n`;
  const metadata = {platform,packageId,version,versionCode:2,sourceSha,signed:true,signerSha256:signer};
  writeFileSync(join(input,apkName), bytes);
  writeFileSync(join(input,checksum), sidecar);
  writeFileSync(join(input,'build.android-tv.json'), JSON.stringify(metadata));
  // Keep real Git, I/O and preparation logic. Only SDK binaries are substituted in fixtures.
  const preload = join(dir,'sdk.cjs');
  writeFileSync(preload, `
const child = require('node:child_process');
const exec = child.execFileSync;
child.execFileSync = (command, args, options) => {
  if (/[/\\\\]aapt(?:\\.exe)?$/.test(command)) return process.env.FIXTURE_BADGING;
  if (/[/\\\\]apksigner(?:\\.bat)?$/.test(command) || /[/\\\\]apksigner\\.jar$/.test(args[1] || '')) {
    if (process.env.FIXTURE_SIGNATURE_ERROR === 'true') throw new Error('APK does not verify');
    return process.env.FIXTURE_CERT;
  }
  return exec(command, args, options);
};
require('node:module').syncBuiltinESMExports();
`);
  const badging = `package: name='${packageId}' versionCode='2' versionName='${version}' platformBuildVersionName='16'\napplication-label:'Tuber'\nuses-feature: name='android.software.leanback'\nleanback-launchable-activity: name='${packageId}.LivingRoomActivity' label='Tuber' icon='' banner='res/drawable/tv_banner.xml'\n`;
  const cert = `Signer #1 certificate SHA-256 digest: ${signer}\n`;
  const run = (override={}, args=[input,target,version,sourceSha,`v${version}`]) => spawnSync(process.execPath,
    ['--import', pathToFileURL(preload).href, path('prepare-android-tv-release.mjs'), ...args],
    {cwd, env:{...process.env,ANDROID_HOME:join(dir,'sdk'),FIXTURE_BADGING:badging,FIXTURE_CERT:cert,...override}, encoding:'utf8'});
  return {...f,input,target,bytes,sidecar,metadata,badging,cert,run};
}

test('TV prepare stages exactly the verified canonical APK and checksum and never overwrites', t => {
  const {run,target,bytes,sidecar} = prepareFixture(t);
  const result = run();
  assert.equal(result.status,0,result.stderr);
  assert.deepEqual(JSON.parse(result.stdout), {download:apkName,checksum});
  assert.deepEqual(readdirSync(target).sort(), [apkName,checksum].sort());
  assert.equal(readFileSync(join(target,apkName),'utf8'),bytes);
  assert.equal(readFileSync(join(target,checksum),'utf8'),sidecar);
  const again = run();
  assert.notEqual(again.status,0);
  assert.match(again.stderr,/already exists/);
  assert.equal(readFileSync(join(target,apkName),'utf8'),bytes);
});

test('TV prepare rejects bad manifest, checksum, signer, TV identity, and dirty source without staging', t => {
  const f = prepareFixture(t);
  const {run,cwd,input,target,badging,cert,sourceSha,sidecar,metadata} = f;
  const expect = (error, override={}, args) => {
    const result = run(override,args);
    assert.notEqual(result.status,0);
    assert.match(result.stderr,error);
    assert.deepEqual(readdirSync(target),[]);
  };
  expect(/preparation arguments/,{},[input,target,version,sourceSha,`v${version}-android`]);
  expect(/exact, clean release checkout/,{},[input,target,version,'f'.repeat(40),`v${version}`]);
  expect(/version must match the full Git commit count/,{},[input,target,'0.1.1',sourceSha,'v0.1.1']);
  writeFileSync(join(cwd,'untracked'),'dirty');
  expect(/exact, clean release checkout/);
  rmSync(join(cwd,'untracked'));
  writeFileSync(join(input,'build.json'),'phone metadata');
  expect(/Expected exactly.*build\.android-tv\.json/);
  rmSync(join(input,'build.json'));
  const external = join(f.dir,'external.apk');
  writeFileSync(external,f.bytes);
  rmSync(join(input,apkName));
  linkSync(external,join(input,apkName));
  expect(/Invalid Android TV input file/);
  rmSync(join(input,apkName));
  writeFileSync(join(input,apkName),f.bytes);
  for (const change of [{platform:'android'},{signed:false},{sourceSha:'f'.repeat(40)},{versionCode:1},{signerSha256:'a'.repeat(64)}]) {
    writeFileSync(join(input,'build.android-tv.json'),JSON.stringify({...metadata,...change}));
    expect(/manifest identity/);
  }
  writeFileSync(join(input,'build.android-tv.json'),JSON.stringify(metadata));
  writeFileSync(join(input,checksum),sidecar.replace(apkName,'Tuber-0.1.2.apk'));
  expect(/checksum sidecar mismatch/);
  writeFileSync(join(input,checksum),sidecar);
  expect(/APK identity or version/,{FIXTURE_BADGING:badging.replace(packageId,'com.everyonesoftware.yourtube')});
  expect(/Leanback launcher/,{FIXTURE_BADGING:badging.replace('leanback-launchable-activity','launchable-activity')});
  expect(/APK signer/,{FIXTURE_CERT:cert.replace(signer,'f'.repeat(64))});
  expect(/APK signer/,{FIXTURE_CERT:cert+cert.replace('#1','#2')});
  expect(/APK does not verify/,{FIXTURE_SIGNATURE_ERROR:'true'});
});

test('TV native smoke refuses a missing APK before touching an emulator', t => {
  const {cwd} = fixture(t);
  const result = spawnSync('bash', [path('test-android-tv-native.sh'), 'no.apk'], {cwd, encoding:'utf8',
    env:{...process.env,RELEASE_VERSION:version,ANDROID_HOME:''}});
  assert.equal(result.status,1);
  assert.match(result.stderr,/Signed Android TV APK required/);
});

test('TV signed producer stages exact bytes only after native smoke passes', t => {
  const {cwd,dir,git} = fixture(t);
  const sdk = join(dir,'sdk'), tools = join(sdk,'build-tools/36.0.0');
  mkdirSync(tools,{recursive:true});
  mkdirSync(join(cwd,'scripts'));
  const sh = (name, body) => writeFileSync(name,`#!/usr/bin/env bash\nset -eu\n${body}\n`,{mode:0o755});
  const noSecrets = '[[ -z ${RELEASE_KEYSTORE_BASE64:-} && -z ${RELEASE_KEYSTORE_PASSWORD:-} && -z ${RELEASE_KEY_ALIAS:-} && -z ${RELEASE_KEY_PASSWORD:-} ]]';
  writeFileSync(join(cwd,'.gitignore'),'/artifacts/\n/apps/android-tv/build/\n');
  sh(join(cwd,'apps/android/gradlew'), `${noSecrets}
dir=apps/android-tv/build/outputs/apk/release
mkdir -p "$dir"
printf 'unsigned fixture' > "$dir/TuberTV-release-unsigned.apk"`);
  sh(join(tools,'aapt'), `printf "%s\\n" "package: name='${packageId}' versionCode='3' versionName='0.1.3' platformBuildVersionName='16'" "leanback-launchable-activity: name='${packageId}.LivingRoomActivity' label='Tuber' banner='res/drawable/tv_banner.xml'"`);
  sh(join(tools,'apksigner'), String.raw`
case "$*" in
  'verify apps/'*) printf 'DOES NOT VERIFY\nERROR: Missing META-INF/MANIFEST.MF\n'; exit 1;;
  'verify --verbose --print-certs '*) printf '%s\n' 'Signer #1 certificate SHA-256 digest: ${signer}';;
  'sign '*)
    while [[ $1 != --out ]]; do shift; done
    [[ $(< "$3") == 'unsigned fixture' ]]
    printf 'signed fixture' > "$2";;
  *) exit 99;;
esac`);
  sh(join(cwd,'scripts/test-android-tv-native.sh'), `
[[ $(< "$1") == 'signed fixture' && ! -e artifacts/android-tv-ci ]]
${noSecrets}
printf 'Smoke reached\\n'
exit "$FIXTURE_SMOKE_STATUS"`);
  git('add','.'); git('commit','-m','producer fixture');
  const sourceSha = git('rev-parse','HEAD');
  const run = status => spawnSync('bash', ['-c','OSTYPE=linux-gnu; source "$1"','fixture',path('build-android-tv.sh')], {cwd, encoding:'utf8',
    env:{...process.env, ANDROID_HOME:sdk.replaceAll('\\','/'), RUNNER_TEMP:dir.replaceAll('\\','/'), GITHUB_SHA:sourceSha,
      GITHUB_EVENT_NAME:'workflow_dispatch', GITHUB_REPOSITORY:'everyonesoftware/tuber', GITHUB_REF:'refs/heads/main',
      RELEASE_VERSION:'0.1.3', RELEASE_ARTIFACT_DIR:'artifacts/android-tv-ci', RELEASE_SIGNING_ENABLED:'true',
      RELEASE_KEYSTORE_BASE64:'ZGlzcG9zYWJsZS1maXh0dXJl', RELEASE_KEYSTORE_PASSWORD:'fixture', RELEASE_KEY_ALIAS:'fixture',
      RELEASE_KEY_PASSWORD:'fixture', FIXTURE_SMOKE_STATUS:String(status)}});
  const target = join(cwd,'artifacts/android-tv-ci');
  const failed = run(71);
  assert.equal(failed.status,71,failed.stderr);
  assert.match(failed.stdout,/Smoke reached/);
  assert.equal(existsSync(target),false);
  const passed = run(0), name = 'Tuber-android-tv-0.1.3.apk';
  assert.equal(passed.status,0,passed.stderr);
  assert.deepEqual(readdirSync(target).sort(),[name,`${name}.sha256`,'build.android-tv.json'].sort());
  assert.equal(readFileSync(join(target,name),'utf8'),'signed fixture');
  assert.equal(readFileSync(join(target,`${name}.sha256`),'utf8'),`${digest('signed fixture')}  ${name}\n`);
  assert.deepEqual(JSON.parse(readFileSync(join(target,'build.android-tv.json'),'utf8')),
    {platform,packageId,version:'0.1.3',versionCode:3,sourceSha,signed:true,signerSha256:signer});
});
