import assert from 'node:assert/strict';
import { existsSync, readFileSync } from 'node:fs';
import test from 'node:test';

const manifestPath = new URL('../apps/android-tv/src/main/AndroidManifest.xml', import.meta.url);

test('TV has its own remote-only launcher without network permissions', () => {
  assert.ok(existsSync(manifestPath), 'The standalone TV app must declare an Android manifest');
  const manifest = readFileSync(manifestPath, 'utf8');
  assert.match(manifest, /<intent-filter>\s*<action android:name="android.intent.action.MAIN"\s*\/>\s*<category android:name="android.intent.category.LEANBACK_LAUNCHER"\s*\/>\s*<\/intent-filter>/);
  assert.match(manifest, /android:name="android.software.leanback" android:required="true"/);
  assert.match(manifest, /android:name="android.hardware.touchscreen" android:required="false"/);
  assert.doesNotMatch(manifest, /android.intent.category.LAUNCHER|<uses-permission\b/);
});
