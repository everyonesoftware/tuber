import test from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';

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
