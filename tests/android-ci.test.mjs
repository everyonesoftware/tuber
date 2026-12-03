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
    const bin = join(cwd, 'bin'); mkdirSync(bin);
    writeFileSync(join(bin, 'gh'), `#!/usr/bin/env node
const fs = require('node:fs');
const args = process.argv.slice(2);
const fixture = JSON.parse(process.env.FIXTURE);
let output;
if (args[0] === 'api' && args[1].includes('/git/ref/tags/')) output = {object:{type:'commit',sha:fixture.tagSource}};
else if (args[0] === 'api' && args[1].includes('/releases/42/assets?')) output = fixture.assets;
else if (args[0] === 'api' && args[1].includes('/releases?')) output = fixture.releases;
else if (args[0] === 'release' && args[1] === 'download') {
  const name = args[args.indexOf('--pattern')+1];
  fs.writeFileSync(require('node:path').join(args.at(-1),name),fixture.files[name]);
} else process.exit(2);
if (output) console.log(JSON.stringify(output));
`, {mode: 0o755});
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
      const env = {...process.env, PATH: `${bin}:${process.env.PATH}`, GITHUB_REPOSITORY: 'everyonesoftware/tuber',
        FIXTURE: JSON.stringify(fixture), GITHUB_EVENT_NAME: event, GITHUB_OUTPUT: output};
      const {android} = JSON.parse(execFileSync(process.execPath, [selector], {cwd, env, encoding: 'utf8'}));
      assert.equal(readFileSync(output, 'utf8'), `android=${android}\n`);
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

test('signed packaging requires emulator smoke before staging the APK', () => {
  const script = readFileSync(packageScript, 'utf8');
  assert.match(script, /unset RELEASE_KEYSTORE_PASSWORD RELEASE_KEY_PASSWORD RELEASE_KEY_ALIAS[\s\S]*bash scripts\/test-android-native\.sh "\$apk"[\s\S]*cp -- "\$apk"/);
});

test('GitHub runners use the Central mirror for plugins and dependencies without changing local builds', () => {
  const settings = readFileSync(new URL('../apps/android/settings.gradle.kts', import.meta.url), 'utf8');
  assert.equal((settings.match(/if \(System.getenv\("GITHUB_ACTIONS"\) == "true"\) \{\s*maven \{ url = uri\("https:\/\/maven-central\.storage-download\.googleapis\.com\/maven2\/"\) \}\s*\} else \{\s*mavenCentral\(\)\s*\}/g) ?? []).length, 2);
});
