import assert from 'node:assert/strict';
import { execFileSync, spawnSync } from 'node:child_process';
import { createHash } from 'node:crypto';
import { existsSync, linkSync, mkdirSync, mkdtempSync, readdirSync, readFileSync, rmSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { fileURLToPath, pathToFileURL } from 'node:url';
import test from 'node:test';
import { validateTvInstrumentation } from '../scripts/validate-android-tv-instrumentation.mjs';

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

test('TV signed native gate refuses to boot without both debug fixture APKs', t => {
  const {cwd} = fixture(t);
  for (const name of ['signed.apk', 'debug.apk']) writeFileSync(join(cwd,name),'fixture');
  for (const args of [['signed.apk'], ['signed.apk','debug.apk','missing-test.apk']]) {
    const result = spawnSync('bash', [path('test-android-tv-native.sh'), ...args], {cwd, encoding:'utf8',
      env:{...process.env,RELEASE_VERSION:version,RELEASE_SIGNING_ENABLED:'true',ANDROID_HOME:''}});
    assert.equal(result.status,1,result.stderr);
    assert.match(result.stderr,/instrumentation requires both debug APKs/);
  }
});

test('TV instrumentation has a bounded deadline above the measured local suite duration', () => {
  const script = readFileSync(path('test-android-tv-native.sh'), 'utf8');
  const deadline = Number(script.match(/timeout --kill-after=15 (\d+) "\$\{adb\[@\]\}" shell am instrument/)?.[1]);
  assert.ok(deadline >= 900 && deadline <= 1200, `Unexpected TV instrumentation deadline: ${deadline}s`);
});

test('TV transcript validator is an explicit TV release input', () => {
  const release = JSON.parse(readFileSync(new URL('../.github/release.json', import.meta.url), 'utf8'));
  assert.ok(release.platforms['android-tv'].inputs.includes('scripts/validate-android-tv-instrumentation.mjs'));
});

test('TV failed instrumentation identifies the fixture without exposing assertion contents', () => {
  const cls = 'com.everyonesoftware.yourtube.TvVideoFeedsTest';
  const method = 'libraryOpensSelectedPlaylistAndBackRestoresItsIndexEntry';
  const fixture = [`INSTRUMENTATION_STATUS: class=${cls}`, `INSTRUMENTATION_STATUS: test=${method}`];
  const input = [...fixture, 'INSTRUMENTATION_STATUS_CODE: 1', ...fixture,
    'INSTRUMENTATION_STATUS: stack=java.lang.AssertionError: PRIVATE_FIXTURE_VALUE',
    `\tat ${cls}.${method}(TvVideoFeedsTest.java:189)`,
    'INSTRUMENTATION_STATUS_CODE: -2', 'FAILURES!!!', 'INSTRUMENTATION_CODE: -1'].join('\r\n');
  const run = transcript => spawnSync(process.execPath, [path('validate-android-tv-instrumentation.mjs')],
    {input:transcript, encoding:'utf8'});
  const failure = run(input);
  assert.equal(failure.status, 1);
  const named = `Android TV fixture failed: ${cls}#${method}`;
  assert.equal(failure.stderr.trim().replaceAll('\r', ''), `${named}\n  at TvVideoFeedsTest.java:189`);
  assert.doesNotMatch(failure.stdout + failure.stderr, /PRIVATE_FIXTURE_VALUE|AssertionError|stack=/);
  // The failing test's own line numbers name the step. Nothing else from the trace is repeated.
  const frames = run(input.replace(`(TvVideoFeedsTest.java:189)`, [
    '(TvVideoFeedsTest.java:189)',
    `\tat ${cls}.await(TvVideoFeedsTest.java:224)`,
    `\tat ${cls}$Fixture.open(TvVideoFeedsTest.java:41)`,
    `\tat ${cls}.${method}(TvVideoFeedsTest.java:189)`,
    `\tat ${cls}.${method}(TvVideoFeedsTest.java:99999)`,
    `\tat ${cls}.${method}(PRIVATE_FIXTURE_VALUE.java:7)`,
    '\tat com.evil.ForeignTest.run(TvVideoFeedsTest.java:8)',
  ].join('\r\n')));
  assert.deepEqual(frames.stderr.trim().split(/\r?\n/), [named,
    '  at TvVideoFeedsTest.java:189', '  at TvVideoFeedsTest.java:224',
    '  at TvVideoFeedsTest.java:41']);
  for (const untrusted of [
    input.replace(fixture[0], 'INSTRUMENTATION_STATUS: class=com.evil.ForeignTest'),
    input.replace(fixture[1], 'INSTRUMENTATION_STATUS: test=PRIVATE_FIXTURE_VALUE'),
    input.replace('INSTRUMENTATION_STATUS_CODE: 1', 'INSTRUMENTATION_STATUS_CODE: 0'),
  ]) {
    const result = run(untrusted);
    assert.equal(result.status, 1);
    assert.doesNotMatch(result.stdout + result.stderr, /PRIVATE_FIXTURE_VALUE|ForeignTest|line 189/);
  }
  const forged = [...fixture, 'INSTRUMENTATION_STATUS_CODE: 1',
    'INSTRUMENTATION_STATUS: stack=java.lang.AssertionError: PRIVATE_FIXTURE_VALUE',
    ...fixture.map(line => line.replace(method, 'privateFixtureValue')),
    'INSTRUMENTATION_STATUS_CODE: 1', ...fixture.map(line => line.replace(method, 'privateFixtureValue')),
    'INSTRUMENTATION_STATUS_CODE: -2', 'INSTRUMENTATION_CODE: -1'].join('\n');
  const forgedFailure = run(forged);
  assert.equal(forgedFailure.status, 1);
  assert.doesNotMatch(forgedFailure.stdout + forgedFailure.stderr, /privateFixtureValue|PRIVATE_FIXTURE_VALUE/);
});

test('TV producer stages signed bytes only after signed smoke and the required native fixtures pass', t => {
  const {cwd,dir,git} = fixture(t);
  const sdk = join(dir,'sdk'), tools = join(sdk,'build-tools/36.0.0');
  const bin = join(dir,'bin'), calls = join(dir,'calls'), results = join(dir,'results');
  for (const subdir of [tools,bin,join(sdk,'platform-tools'),join(sdk,'emulator'),
    join(sdk,'cmdline-tools/latest/bin'),join(sdk,'system-images/android-36/android-tv/x86_64')]) mkdirSync(subdir,{recursive:true});
  writeFileSync(join(sdk,'system-images/android-36/android-tv/x86_64/package.xml'),'');
  mkdirSync(join(cwd,'scripts'));
  const sh = (name, body) => writeFileSync(name,`#!/usr/bin/env bash\nset -eu\n${body}\n`,{mode:0o755});
  const noSecrets = '[[ -z ${RELEASE_KEYSTORE_BASE64:-} && -z ${RELEASE_KEYSTORE_PASSWORD:-} && -z ${RELEASE_KEY_ALIAS:-} && -z ${RELEASE_KEY_PASSWORD:-} ]]';
  writeFileSync(join(cwd,'.gitignore'),'/artifacts/\n/apps/android-tv/build/\n');
  sh(join(cwd,'apps/android/gradlew'), `${noSecrets}
printf 'gradle %s\\n' "$*" >> "$FIXTURE_CALLS"
dir=apps/android-tv/build/outputs/apk
mkdir -p "$dir/release"
printf 'unsigned fixture' > "$dir/release/TuberTV-release-unsigned.apk"
if [[ " $* " == *' :assembleDebug '* && " $* " == *' :assembleDebugAndroidTest '* ]]; then
  mkdir -p "$dir/debug" "$dir/androidTest/debug"
  printf 'debug fixture' > "$dir/debug/TuberTV-debug.apk"
  printf 'androidTest fixture' > "$dir/androidTest/debug/TuberTV-debug-androidTest.apk"
fi`);
  sh(join(tools,'aapt'), `printf "%s\\n" "package: name='${packageId}' versionCode='3' versionName='0.1.3' platformBuildVersionName='16'" "leanback-launchable-activity: name='${packageId}.LivingRoomActivity' label='Tuber' banner='res/drawable/tv_banner.xml'"`);
  sh(join(tools,'apksigner'), String.raw`
case "$*" in
  'verify apps/'*) printf 'DOES NOT VERIFY\nERROR: Missing META-INF/MANIFEST.MF\n'; exit 1;;
  'verify --verbose --print-certs '*) printf '%s\n' 'Signer #1 certificate SHA-256 digest: ${signer}';;
  'verify '*) [[ $(< "$2") == 'signed fixture' ]];;
  'sign '*)
    while [[ $1 != --out ]]; do shift; done
    [[ $(< "$3") == 'unsigned fixture' ]]
    printf 'signed fixture' > "$2";;
  *) exit 99;;
esac`);
  // Exercise the real native gate with a fake SDK; no emulator or device is accessed.
  sh(join(cwd,'scripts/test-android-tv-native.sh'), 'OSTYPE=linux-gnu\n' + readFileSync(path('test-android-tv-native.sh'),'utf8'));
  writeFileSync(join(cwd,'scripts/validate-android-tv-instrumentation.mjs'), readFileSync(path('validate-android-tv-instrumentation.mjs')));
  sh(join(sdk,'cmdline-tools/latest/bin/avdmanager'), String.raw`
[[ $* == 'create avd -n '* ]]
printf '%s\n' "$4" > "$ANDROID_AVD_HOME/name"`);
  sh(join(sdk,'emulator/emulator'), String.raw`
printf '%s\n' "$$" > "$ANDROID_AVD_HOME/pid"
exec sleep 180`);
  sh(join(bin,'node'), `${noSecrets}
if [[ $1 == scripts/validate-android-tv-instrumentation.mjs ]]; then exec "$FIXTURE_NODE" "$@"; fi
[[ $1 == apps/android-tv/smoke.mjs && $3 == emulator-5556 && ! -e artifacts/android-tv-ci ]]
printf 'smoke\\n' >> "$FIXTURE_CALLS"
exit "$FIXTURE_SMOKE_STATUS"`);
  sh(join(sdk,'platform-tools/adb'), String.raw`
if [[ $* == devices ]]; then exit 0; fi
[[ $1 == -s && $2 == emulator-5556 ]]
shift 2
case "$*" in
  'emu avd name') [[ -s $ANDROID_AVD_HOME/pid ]] && printf '%s\nOK\n' "$(< "$ANDROID_AVD_HOME/name")";;
  'emu kill') kill "$(< "$ANDROID_AVD_HOME/pid")";;
  'shell getprop sys.boot_completed') echo 1;;
  'shell getprop ro.build.version.sdk') echo 36;;
  'shell getprop ro.product.cpu.abi') echo x86_64;;
  'shell pm has-feature android.software.leanback') echo true;;
  'shell pm path android') echo package:android;;
  'shell dumpsys package ${packageId}') printf '    versionName=0.1.3\n    versionCode=3 minSdk=26\n';;
  'shell pm path ${packageId}') echo package:/data/app/fixture/base.apk;;
  'shell sha256sum '*) sha256sum "$ANDROID_AVD_HOME/installed";;
  'shell input keyevent KEYCODE_WAKEUP') ;;
  'install --no-streaming '*)
    printf 'install %s\n' "$(< "$3")" >> "$FIXTURE_CALLS"
    cp "$3" "$ANDROID_AVD_HOME/installed";;
  'uninstall '*) printf '%s\n' "$*" >> "$FIXTURE_CALLS"; printf 'Success\r\n';;
  'shell am instrument -w -r ${packageId}.test/androidx.test.runner.AndroidJUnitRunner')
    [[ ! -e artifacts/android-tv-ci ]]
    printf 'instrument\n' >> "$FIXTURE_CALLS"
    cat "$FIXTURE_RESULTS";;
  *) printf 'Unexpected adb call: %s\n' "$*" >&2; exit 99;;
esac`);
  git('add','.'); git('commit','-m','producer fixture');
  const sourceSha = git('rev-parse','HEAD');
  const posix = name => name.replaceAll('\\','/').replace(/^([a-z]):\//i, (_, drive) => process.platform === 'win32' ? `/${drive.toLowerCase()}/` : `${drive}:/`);
  const run = (output, signing='true', smokeStatus='0') => {
    writeFileSync(calls,'');
    writeFileSync(results,output);
    return spawnSync('bash', ['-c','export PATH="$FIXTURE_BIN:$PATH"; OSTYPE=linux-gnu; source "$1"','fixture',path('build-android-tv.sh')], {
    cwd, encoding:'utf8', timeout:process.platform === 'win32' ? 90_000 : 30_000,
    env:{...process.env, ANDROID_HOME:posix(sdk), RUNNER_TEMP:posix(dir), GITHUB_SHA:sourceSha, GITHUB_ACTIONS:'false', TV_SMOKE_PORT:'5556',
      FIXTURE_BIN:posix(bin), FIXTURE_NODE:posix(process.execPath), FIXTURE_CALLS:posix(calls), FIXTURE_RESULTS:posix(results), FIXTURE_SMOKE_STATUS:smokeStatus,
      GITHUB_EVENT_NAME:'workflow_dispatch', GITHUB_REPOSITORY:'everyonesoftware/tuber', GITHUB_REF:'refs/heads/main',
      RELEASE_VERSION:'0.1.3', RELEASE_ARTIFACT_DIR:'artifacts/android-tv-ci', RELEASE_SIGNING_ENABLED:signing,
      RELEASE_KEYSTORE_BASE64:'ZGlzcG9zYWJsZS1maXh0dXJl', RELEASE_KEYSTORE_PASSWORD:'fixture', RELEASE_KEY_ALIAS:'fixture',
      RELEASE_KEY_PASSWORD:'fixture'}});
  };
  const target = join(cwd,'artifacts/android-tv-ci');
  const commandLog = () => readFileSync(calls,'utf8').trim().split('\n');
  const gradle = 'gradle -p apps/android-tv -PtuberTvBuildVersion=0.1.3 :lintDebug :assembleRelease';
  const unsigned = run('', 'false'), unsignedName = 'Tuber-android-tv-0.1.3-unsigned.apk';
  assert.equal(unsigned.status,0,unsigned.stderr);
  assert.deepEqual(commandLog(),[`${gradle} --console=plain --max-workers=2`]);
  assert.equal(readFileSync(join(target,unsignedName),'utf8'),'unsigned fixture');
  assert.equal(readFileSync(join(target,`${unsignedName}.sha256`),'utf8'),`${digest('unsigned fixture')}  ${unsignedName}\n`);
  assert.deepEqual(JSON.parse(readFileSync(join(target,'build.android-tv.json'),'utf8')),
    {platform,packageId,version:'0.1.3',versionCode:3,sourceSha,signed:false,signerSha256:null});
  rmSync(target,{recursive:true});
  const { full, without, result } = instrumentationFixture();
  const failedSmoke = run(full, 'true', '71');
  assert.equal(failedSmoke.status,71,failedSmoke.error ?? failedSmoke.stderr);
  assert.deepEqual(commandLog().slice(1),['install signed fixture','smoke']);
  assert.equal(existsSync(target),false);

  const missingStartup = without(result('com.everyonesoftware.yourtube.TvStartupDiagnosticsTest',
    'remoteChecklistTracksHeldFailureAndFreshNativeRetry'));
  const failed = run('INSTRUMENTATION_STATUS: stream=private-assertion-value\n' + missingStartup);
  assert.equal(failed.status,1,failed.error ?? failed.stderr);
  assert.match(failed.stderr,/Android TV native instrumentation did not complete successfully/);
  assert.doesNotMatch(failed.stdout+failed.stderr,/private-assertion-value/);
  assert.deepEqual(commandLog().slice(1),['install signed fixture','smoke',`uninstall ${packageId}`,
    'install debug fixture','install androidTest fixture','instrument']);
  assert.equal(existsSync(target),false);

  const passed = run(full.replaceAll('\n','\r\n')), name = 'Tuber-android-tv-0.1.3.apk';
  assert.equal(passed.status,0,passed.error ?? passed.stderr);
  assert.match(passed.stdout,/Android TV native instrumentation passed: 58 tests\./);
  assert.deepEqual(commandLog(),[`${gradle} :assembleDebug :assembleDebugAndroidTest --console=plain --max-workers=2`,
    'install signed fixture','smoke',`uninstall ${packageId}`,'install debug fixture','install androidTest fixture','instrument',
    `uninstall ${packageId}.test`,`uninstall ${packageId}`]);
  assert.deepEqual(readdirSync(target).sort(),[name,`${name}.sha256`,'build.android-tv.json'].sort());
  assert.equal(readFileSync(join(target,name),'utf8'),'signed fixture');
  assert.equal(readFileSync(join(target,`${name}.sha256`),'utf8'),`${digest('signed fixture')}  ${name}\n`);
  assert.deepEqual(JSON.parse(readFileSync(join(target,'build.android-tv.json'),'utf8')),
    {platform,packageId,version:'0.1.3',versionCode:3,sourceSha,signed:true,signerSha256:signer});
});

// Independent acceptance fixtures: don't derive these from the production requirements.
function instrumentationFixture() {
  const result = (name, test='fixture', code=0) => `INSTRUMENTATION_STATUS: class=${name}\nINSTRUMENTATION_STATUS: test=${test}\nINSTRUMENTATION_STATUS_CODE: 1\nINSTRUMENTATION_STATUS: class=${name}\nINSTRUMENTATION_STATUS: test=${test}\nINSTRUMENTATION_STATUS_CODE: ${code}\n`;
  const end = n => `INSTRUMENTATION_RESULT: stream=\n\nOK (${n} test${n === 1 ? '' : 's'})\n\nINSTRUMENTATION_CODE: -1\n`;
  const qrClass = `${packageId}.TvAccountQrTest`;
  const qr = result(qrClass), accounts = result('com.everyonesoftware.yourtube.TvAccountsTest');
  const refresh = result('com.everyonesoftware.yourtube.TvRefreshDispatchTest');
  const searchClass = 'com.everyonesoftware.yourtube.TvSearchTest';
  const retry = result(searchClass, 'publicSearchRetriesTimeoutAndReturnsToTheLaunchingControl');
  const cancel = result(searchClass, 'leavingSearchCancelsThePendingRequestAndDoesNotRestoreItsResult');
  const switchProfile = result(searchClass, 'switchingBetweenSameNamedProfilesRetiresSearch');
  const play = result(searchClass, 'searchResultPlaysNativeMediaAndBackRestoresTheResult');

  const home = result('com.everyonesoftware.yourtube.TvHomeTest', 'refreshReadsSelectedProfileAndRendersBrowsableShelves');
  const homeSwitch = result('com.everyonesoftware.yourtube.TvHomeTest', 'heldHomeDoesNotBlockAccountSwitchOrRenderOnTheNewProfile');
  const controls = 'com.everyonesoftware.yourtube.TvPlaybackControlsTest';
  const speed = result(controls, 'remoteSelectsSpeedWithoutRestartingPlayback');
  const quality = result(controls, 'remoteSwitchesVideoHeightAndReturnsToAdaptiveWithoutResettingPlayback');
  const feeds = result('com.everyonesoftware.yourtube.TvVideoFeedsTest', 'privateFeedsReadOnePagePreserveRowsAndReturnFocus');
  const playbackResume = 'com.everyonesoftware.yourtube.TvPlaybackResumeTest';
  const profileOwnership = 'com.everyonesoftware.yourtube.TvAccountOwnershipTest';
  const privacy = 'com.everyonesoftware.yourtube.TvFeedPrivacyTest';
  const newFixtures = [
    [controls, 'fullscreenStartsOnTransportAndTimelineEnterTogglesPlayback'],
    ['com.everyonesoftware.yourtube.TvSeekPreviewTest', 'paintsTimestampFallbackAndOnlyTheLatestFrame'],
    ['com.everyonesoftware.yourtube.TvStoryboardProviderTest', 'downloadsOnlyTheRequestedSheetWithNoCredentials'],
    ['com.everyonesoftware.yourtube.TvVideoFeedsTest', 'libraryOpensSelectedPlaylistAndBackRestoresItsIndexEntry'],
    ['com.everyonesoftware.yourtube.TvHomeTest', 'homeOnlyLoadsOnCommittedHomeVisits'],
    ['com.everyonesoftware.yourtube.TvHomePagingTest', 'bottomActionRetriesAndAppendsWithoutDuplicateVideosOrCursorLoops'],
    ['com.everyonesoftware.yourtube.TvHomePagingTest', 'leavingHomeRetiresHeldPageAndCursorBeforeTheNextVisit'],
    ['com.everyonesoftware.yourtube.TvHomePagingTest', 'switchingAccountRetiresHeldPageAndCursor'],
    ['com.everyonesoftware.yourtube.TvHistoryPagingTest', 'remotePagingRetriesAndPreservesCardsUntilSuccessfulRefresh'],
    ['com.everyonesoftware.yourtube.TvHistoryPagingTest', 'leavingHistoryRetiresAHeldContinuationBeforeReentry'],
    ['com.everyonesoftware.yourtube.TvHistorySearchTest', 'localSearchUsesRemoteKeyboardAndKeepsResultFocusWithoutPaging'],
    ['com.everyonesoftware.yourtube.TvHistorySearchTest', 'searchIsClearedAfterAccountCheckFailureOrProfileSwitch'],
    ['com.everyonesoftware.yourtube.TvPlaybackChaptersTest', 'remoteChapterSelectionPreservesPlayerAndPlayState'],
    ['com.everyonesoftware.yourtube.TvPlaybackChaptersTest', 'noChapterControlForMissingOrInvalidCreatorChapters'],
    ['com.everyonesoftware.yourtube.TvPlaybackInformationTest', 'remoteScrollsDescriptionAndBackPreservesPlayback'],
    ['com.everyonesoftware.yourtube.TvPlaybackInformationTest', 'remoteCanReachInformationWithEitherOrNeitherOptionalControl'],
    ['com.everyonesoftware.yourtube.TvPlaybackInformationTest', 'informationDoesNotReplaceFailureRecovery'],
    ['com.everyonesoftware.yourtube.TvPlaybackCopyLinkTest', 'remoteCopiesOnlyOnCenterAndReturnsToVideoInformation'],
    ['com.everyonesoftware.yourtube.TvStartupDiagnosticsTest', 'remoteChecklistTracksHeldFailureAndFreshNativeRetry'],
    ['com.everyonesoftware.yourtube.TvSubscriptionFiltersTest', 'remoteFiltersKeepIndependentPagesAndPlayerReturn'],
    ['com.everyonesoftware.yourtube.TvCrossVisitResumeTest', 'cardFallbackCompletionAndSwitchBackRespectSelectionEpoch'],

    ['com.everyonesoftware.yourtube.TvPlaybackPlaylistTest', 'remotePickerKeepsUnknownAndNeverReplaysAmbiguousEdits'],
    ['com.everyonesoftware.yourtube.TvPlaybackPlaylistTest', 'creationDefaultsPrivateAndOnlyClaimsSuccessForVerifiedNewId'],
    ['com.everyonesoftware.yourtube.TvPlaybackPlaylistTest', 'delayedCreationNeedsExactIdMembershipAndVisibility'],
    ['com.everyonesoftware.yourtube.TvPlaybackPlaylistTest', 'creationEvidenceSurvivesDismissalDuringReadback'],
    ...[
      'confirmedNativePlaybackReportsTailAndBackDetaches',
      'nativeSeekSeparatesWatchedRanges',
      'backFinishesWhileTailReplyIsHeld',
      'optedOutPlaybackAdvancesAndTeardownSendsNothing',
      'accountRetirementDuringHeldLookupPreventsStartAndBackDetaches',
      'advancingClockAndUnrelatedDiscontinuitiesDoNotConfirmMissingSeek',
      'rapidSeeksWithNativePlaybackThreadHeldOnlyReportTheFinalLanding',
      'backCancelsStartWhenHeldLookupReturnsInsideCloseBudget',
      'backDoesNotDrainProgressFromAStartAcknowledgedAfterClose',
      'pauseCheckpointsWithoutClosingTheNativePlayer',
      'backgroundCheckpointsAndSameActivityContinuesTheAcknowledgedReport',
      'offThenOnDuringHeldLookupCannotReviveOldConsent',
    ].map(method => ['com.everyonesoftware.yourtube.TvNativeHistoryTest', method]),
    [playbackResume, 'restoresManualQualityOnSameActivityWithNewPlayer'],
    [playbackResume, 'restoresSpeedAndFallsBackToAutoWhenManualHeightDisappears'],
    [profileOwnership, 'sameNamedProfileCommitRetiresHeldTransportAdmission'],
    [profileOwnership, 'switchingAwayAndBackCannotReviveHeldAdmission'],
    [profileOwnership, 'profileCommitDropsAlreadyAdmittedLateReply'],
    [privacy, 'failedForegroundRestoreHidesHistoryAndOffersRetry'],
    [privacy, 'delayedDialogCommitCannotEnableHistoryUntilForegroundRestore'],
    [privacy, 'reconnectIsNotPresentedAsTransientHistoryRefresh'],
    ['com.everyonesoftware.yourtube.TvPlaybackCaptionsTest', 'remoteLoadsAndRendersCaptionsThenOffCancelsPendingTrack'],
  ];
  const required = [qr, accounts, refresh, retry, cancel, switchProfile, play, home, homeSwitch, speed, quality, feeds,
    ...newFixtures.map(([cls,method])=>result(cls,method))];
  const full = required.join('') + end(required.length);
  const without = (...omitted) => required.filter(entry => !omitted.includes(entry)).join('') + end(required.length - omitted.length);
  const invalid = [
    ['assertion status despite a complete passing summary',result(qrClass,'fixture',-2) + full],
    ['JUnit failures marker despite a complete passing summary','FAILURES!!!\n' + full],
    ['runner failure despite a complete passing summary','INSTRUMENTATION_FAILED: private-assertion-value\n' + full],
    ['crash even with a success summary', 'INSTRUMENTATION_RESULT: shortMsg=Process crashed.\n'+full],
    ['successful adb exit but no tests',end(0)],
    ['missing search class',without(retry, cancel, switchProfile, play)],
    ['missing successful completion',required.join('')+end(required.length+1)],
    ['missing final runner code',full.replace('INSTRUMENTATION_CODE: -1','')],
    ['unsuccessful final runner code',full.replace('INSTRUMENTATION_CODE: -1','INSTRUMENTATION_CODE: 0')],
    ['duplicate runner summary',full+`OK (${required.length} tests)\n`],
    ['duplicate final runner code',full+'INSTRUMENTATION_CODE: -1\n'],
    ['duplicate required completion',required.join('')+retry+end(required.length+1)],
    ...required.map(entry => {
      const [cls, method] = entry.split('\n').slice(0,2).map(line => line.split('=')[1]);
      return [`missing ${method === 'fixture' ? cls : `${cls}#${method}`}`,without(entry)];
    }),
  ];
  return { full, without, result, invalid };
}

const transcript = instrumentationFixture();
test('TV transcript validator accepts complete LF and CRLF transcripts', () => {
  assert.equal(validateTvInstrumentation(transcript.full),58);
  assert.equal(validateTvInstrumentation(transcript.full.replaceAll('\n',String.fromCharCode(13,10))),58);
});
for (const [label, output] of transcript.invalid) {
  test(`TV transcript validator rejects ${label}`, () => assert.equal(validateTvInstrumentation(output),null));
}
