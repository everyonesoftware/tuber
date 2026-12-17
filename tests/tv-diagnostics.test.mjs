import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import test from 'node:test';

const source = (file) => readFileSync(new URL(`../apps/android-tv/src/main/${file}`, import.meta.url), 'utf8');

test('Android TV exposes ADB diagnostics without a storage permission', () => {
  const resources = source('res/values/strings.xml');
  const activity = source('java/com/everyonesoftware/tuber/tv/LivingRoomActivity.java');
  assert.match(resources, /name="tv_diagnostics_adb">Save logs for ADB</);
  assert.match(activity, /TvDiagnostics\.show\(this/);
  assert.doesNotMatch(source('AndroidManifest.xml'), /(?:READ|WRITE|MANAGE)_EXTERNAL_STORAGE/);
});
