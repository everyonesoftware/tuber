import test from 'node:test';
import assert from 'node:assert/strict';
import { execFileSync, spawnSync } from 'node:child_process';
import { mkdirSync, mkdtempSync, readFileSync, rmSync, writeFileSync } from 'node:fs';
import { join } from 'node:path';
import { tmpdir } from 'node:os';
import { fileURLToPath } from 'node:url';
import { selectsWindows, sha256 } from '../scripts/release-tools.mjs';

const selector = fileURLToPath(new URL('../scripts/select-android.mjs', import.meta.url));
const packageScript = fileURLToPath(new URL('../scripts/build-android.sh', import.meta.url));

test('CI compares Android inputs with the verified publication, including accumulated changes', () => {
  const cwd = mkdtempSync(join(tmpdir(), 'yourtube-android-ci-'));
  const git = (...args) => execFileSync('git', args, {cwd, encoding: 'utf8'}).trim();
  const output = join(cwd, 'github-output');
  try {
    git('init', '--initial-branch=main'); git('config', 'user.email', 'test@example.invalid'); git('config', 'user.name', 'Fixture');
    git('commit', '--allow-empty', '-m', 'initial');
    const commit = (path) => {
      const before = git('rev-parse', 'HEAD');
      mkdirSync(join(cwd, path, '..'), {recursive: true}); writeFileSync(join(cwd, path), 'fixture');
      git('add', path); git('commit', '-m', path);
      return before;
    };
    // Interpose only gh in the selector subprocess; keep Git and asset readback real.
    // An extensionless shebang shim cannot shadow gh.exe in native Windows Node.
    const preload = join(cwd, 'fixture-gh.cjs');
    writeFileSync(preload, `
const child = require('node:child_process');
const fs = require('node:fs');
const path = require('node:path');
const fixture = JSON.parse(process.env.FIXTURE);
const execFileSync = child.execFileSync;
child.execFileSync = (command, args, options) => {
  if (command !== 'gh') return execFileSync(command, args, options);
  const root = 'repos/everyonesoftware/tuber/';
  if (args[0] === 'api') {
    if (args[1] === root + 'git/ref/tags/v0.1.42-android') return JSON.stringify({object:{type:'commit',sha:fixture.tagSource}});
    if (args[1] === root + 'releases/42/assets?per_page=100&page=1') return JSON.stringify(fixture.assets);
    if (args[1] === root + 'releases?per_page=100&page=1') return JSON.stringify(fixture.releases);
  }
  if (args[0] === 'release' && args[1] === 'download' && args[2] === 'v0.1.42-android' &&
      args[3] === '--repo' && args[4] === 'everyonesoftware/tuber' && args[5] === '--pattern' &&
      Object.hasOwn(fixture.files, args[6]) && args[7] === '--dir' && args.length === 9) {
    fs.writeFileSync(path.join(args[8], args[6]), fixture.files[args[6]]);
    return '';
  }
  throw new Error('Unexpected gh fixture invocation');
};
require('node:module').syncBuiltinESMExports();
`);
    const run = (before, event = 'push', tampered = false, branded = false) => {
      writeFileSync(output, '');
      const name = `${branded ? 'Tuber' : 'YourTube'}-0.1.42.apk`, tag = 'v0.1.42-android';
      const apk = 'fixture apk';
      const files = {[name]: apk, [`${name}.sha256`]: `${sha256(apk)}  ${name}\n`,
        'build.json': JSON.stringify({platform:'android',packageId:'com.everyonesoftware.yourtube',version:'0.1.42',versionCode:42,
          signed:true,signerSha256:'a33a5795b34a59d9c7df53f787c2c112508cd7c81d5be78392a9e6a247ab21ee',sourceSha:before})};
      const fixture = {files,tagSource:tampered ? 'b'.repeat(40) : before,
        releases:[{id:42,tag_name:tag,draft:false,prerelease:false}],assets:Object.entries(files).map(([filename, data],i)=>({
          id:i+1,name:filename,state:'uploaded',size:Buffer.byteLength(data),digest:`sha256:${sha256(data)}`,
          browser_download_url:`https://github.com/everyonesoftware/${branded ? 'tuber' : 'yourtube'}/releases/download/${tag}/${filename}`}))};
      const env = {...process.env, GITHUB_REPOSITORY: 'everyonesoftware/tuber',
        FIXTURE: JSON.stringify(fixture), GITHUB_EVENT_NAME: event, GITHUB_OUTPUT: output};
      const {android, baseline} = JSON.parse(execFileSync(process.execPath,
        ['--require', preload, selector], {cwd, env, encoding: 'utf8'}));
      assert.equal(readFileSync(output, 'utf8'), `android=${android}\n`);
      const isAncestor = spawnSync('git', ['merge-base', '--is-ancestor', before, 'HEAD'], {cwd}).status === 0;
      assert.equal(baseline, !tampered && isAncestor ? before : null);
      return android;
    };
    assert.equal(run(commit('docs/ANDROID.md')), false);
    assert.equal(run(commit('apps/windows/YourTube.App/MainWindow.cs')), false);
    assert.equal(run(commit('apps/android/app/build.gradle.kts')), true);
    assert.equal(run(commit('apps/windows/YourTube.Playback.NativeValidation/Fixtures/audio.mp4')), true);
    assert.equal(run(commit('scripts/build-android.sh')), true);
    assert.equal(run(commit('scripts/release-tools.mjs')), true);
    const beforeQueuedPush = commit('apps/android/pending-change');
    const beforeDocsPush = commit('docs/queued-run-replacement.md');
    assert.equal(run(beforeQueuedPush), true);
    assert.equal(run(beforeDocsPush), false);
    assert.equal(run(beforeDocsPush, 'push', true), true);
    assert.equal(run(git('rev-parse', 'HEAD'), 'workflow_dispatch'), false);
    assert.equal(run(git('rev-parse', 'HEAD'), 'workflow_dispatch', false, true), false);
    assert.equal(run('0'.repeat(40)), true);
    assert.equal(run('a'.repeat(40)), true);
    assert.equal(selectsWindows(['scripts/build-android.sh', 'scripts/select-android.mjs']), false);
  } finally { rmSync(cwd, {recursive: true, force: true}); }
});

test('Android CI refuses signing, invalid versions, and unexpected destinations before Gradle', () => {
  const safe = {RELEASE_SIGNING_ENABLED: 'false', RELEASE_VERSION: '0.1.42', RELEASE_ARTIFACT_DIR: 'artifacts/android-ci'};
  for (const [overrides, expected] of [
    [{RELEASE_SIGNING_ENABLED: 'true', GITHUB_EVENT_NAME: 'pull_request', GITHUB_REF: 'refs/heads/main', GITHUB_REPOSITORY: 'everyonesoftware/tuber'}, /requires a trusted Tuber main run/],
    [{RELEASE_SIGNING_ENABLED: 'true', GITHUB_EVENT_NAME: 'workflow_dispatch', GITHUB_REF: 'refs/heads/feature'}, /requires a trusted Tuber main run/],
    [{RELEASE_SIGNING_ENABLED: 'true', GITHUB_EVENT_NAME: 'push', GITHUB_REF: 'refs/heads/main', GITHUB_REPOSITORY: 'everyonesoftware/tuber', RELEASE_KEYSTORE_BASE64: ''}, /Missing Android signing input: RELEASE_KEYSTORE_BASE64/],
    [{RELEASE_VERSION: '0.1.042'}, /Invalid Android build version/],
    [{RELEASE_VERSION: '0.1.9999999999'}, /Invalid Android build version/],
    [{RELEASE_ARTIFACT_DIR: 'artifacts/release'}, /Unexpected Android staging path/],
  ]) {
    const result = spawnSync('bash', [packageScript], {env: {...process.env, ...safe, ...overrides}, encoding: 'utf8'});
    assert.equal(result.status, 1);
    assert.match(result.stderr, expected);
  }
});

test('Android packaging requires the exact source commit count before running Gradle', () => {
  const cwd = mkdtempSync(join(tmpdir(), 'tuber-android-version-'));
  const git = (...args) => execFileSync('git', args, {cwd, encoding: 'utf8'}).trim();
  try {
    git('init', '--initial-branch=main'); git('config', 'user.email', 'test@example.invalid'); git('config', 'user.name', 'Fixture');
    mkdirSync(join(cwd,'apps/android'), {recursive:true});
    writeFileSync(join(cwd,'apps/android/gradlew'), '#!/usr/bin/env bash\nprintf "Gradle fixture reached\\n"\nexit 73\n');
    git('add','apps/android/gradlew'); git('commit','-m','first'); git('commit','--allow-empty','-m','second');
    const run = (version) => spawnSync('bash', [packageScript], {cwd, encoding:'utf8', env:{...process.env,
      GITHUB_SHA:git('rev-parse','HEAD'), RELEASE_SIGNING_ENABLED:'false', RELEASE_VERSION:version,
      RELEASE_ARTIFACT_DIR:'artifacts/android-ci'}});
    const stale = run('0.1.1');
    assert.equal(stale.status, 1);
    assert.match(stale.stderr, /Android build version must match the full Git commit count/);
    assert.doesNotMatch(stale.stdout, /Gradle fixture reached/);
    const exact = run('0.1.2');
    assert.equal(exact.status, 73);
    assert.match(exact.stdout, /Gradle fixture reached/);
  } finally { rmSync(cwd, {recursive:true, force:true}); }
});

test('signed packaging requires emulator smoke before staging the APK', () => {
  const script = readFileSync(packageScript, 'utf8');
  assert.match(script, /unset RELEASE_KEYSTORE_PASSWORD RELEASE_KEY_PASSWORD RELEASE_KEY_ALIAS[\s\S]*bash scripts\/test-android-native\.sh "\$apk"[\s\S]*cp -- "\$apk"/);
});

test('GitHub runners use the Central mirror for plugins and dependencies without changing local builds', () => {
  const settings = readFileSync(new URL('../apps/android/settings.gradle.kts', import.meta.url), 'utf8');
  assert.equal((settings.match(/if \(System.getenv\("GITHUB_ACTIONS"\) == "true"\) \{\s*maven \{ url = uri\("https:\/\/maven-central\.storage-download\.googleapis\.com\/maven2\/"\) \}\s*\} else \{\s*mavenCentral\(\)\s*\}/g) ?? []).length, 2);
});

test('the public Android Common mirror includes updater transfer without widening the icon candidate', () => {
  const settings = readFileSync(new URL('../apps/android/settings.gradle.kts', import.meta.url), 'utf8');
  const [candidate, mirror] = settings.split('val mirror =');
  const includedModules = source => Array.from(source.matchAll(/includeModule\("net\.everyonesoftware\.android", "([^"]+)"\)/g), match => match[1]).sort();
  assert.deepEqual(includedModules(candidate), ['launcher-icons']);
  assert.deepEqual(includedModules(mirror), ['apk-transfer', 'launcher-icons', 'updates-ui']);
});
