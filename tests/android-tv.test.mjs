import assert from 'node:assert/strict';
import { existsSync, readFileSync } from 'node:fs';
import test from 'node:test';

const manifestPath = new URL('../apps/android-tv/src/main/AndroidManifest.xml', import.meta.url);
const phoneUpdateModel = new URL('../apps/android/app/src/main/java/com/everyonesoftware/yourtube/AndroidUpdateModel.java', import.meta.url);

test('installed phone updater uses the new phone filename, not the TV filename', () => {
  assert.match(readFileSync(phoneUpdateModel, 'utf8'), /new GitHubApkClient\("everyonesoftware", "tuber", "Tuber-android", true\)/);
});

test('TV keeps its remote-only launcher and opts in only to network access and package installation', () => {
  assert.ok(existsSync(manifestPath), 'The standalone TV app must declare an Android manifest');
  const manifest = readFileSync(manifestPath, 'utf8');
  assert.match(manifest, /<intent-filter>\s*<action android:name="android.intent.action.MAIN"\s*\/>\s*<category android:name="android.intent.category.LEANBACK_LAUNCHER"\s*\/>\s*<\/intent-filter>/);
  assert.match(manifest, /android:name="android.software.leanback" android:required="true"/);
  assert.match(manifest, /android:name="android.hardware.touchscreen" android:required="false"/);
  assert.doesNotMatch(manifest, /android.intent.category.LAUNCHER/);
  assert.deepEqual([...manifest.matchAll(/<uses-permission\s+android:name="([^"]+)"/g)].map(m => m[1]), [
    'android.permission.INTERNET', 'android.permission.REQUEST_INSTALL_PACKAGES'
  ]);
});

test('TV release inputs cover reused Android provider sources', () => {
  const tv = JSON.parse(readFileSync(new URL('../.github/release.json', import.meta.url), 'utf8')).platforms['android-tv'];
  const gradle = readFileSync(new URL('../apps/android-tv/build.gradle.kts', import.meta.url), 'utf8');
  const shared = gradle.match(/sources\.from\(listOf\(([\s\S]+?)\)\s*\.map/)[1];
  assert.match(shared, /"PublicVideoSearch"/);
  for (const [, file] of shared.matchAll(/"([A-Za-z]+)"/g)) {
    assert.ok(tv.inputs.includes(`apps/android/app/src/main/java/com/everyonesoftware/yourtube/${file}.java`), file);
  }
});

test('TV keeps the current-account action in the sidebar without a signed-out placeholder', () => {
  const activity = readFileSync(new URL('../apps/android-tv/src/main/java/com/everyonesoftware/tuber/tv/LivingRoomActivity.java', import.meta.url), 'utf8');
  const railLayout = activity.slice(activity.indexOf('LinearLayout nav = column()'), activity.indexOf('View divider = new View(this)'));
  assert.doesNotMatch(railLayout, /signed_out|railAccount/);
  assert.match(railLayout, /R\.string\.switch_accounts/);
  assert.match(railLayout, /nav\.addView\(avatarFrame, avatarSize\)/);
  assert.match(activity, /R\.string\.current_profile/);
});
