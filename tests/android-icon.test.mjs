import { readFileSync } from 'node:fs';
import assert from 'node:assert/strict';
import test from 'node:test';

const source = new URL('../apps/android/app/src/main/', import.meta.url);
const read = path => readFileSync(new URL(path, source), 'utf8');

test('Android application and round launcher use the YourTube camera', () => {
  const app = read('AndroidManifest.xml').match(/<application\b[^>]*>/)?.[0];
  assert.match(app, /android:icon="@mipmap\/yourtube_launcher"/);
  assert.match(app, /android:roundIcon="@mipmap\/yourtube_launcher"/);
  const adaptive = read('res/mipmap-anydpi-v26/yourtube_launcher.xml');
  assert.match(adaptive, /<adaptive-icon\b/);
  assert.match(adaptive, /<background android:drawable="@color\/yourtube_launcher_background"/);
  for (const layer of ['foreground', 'monochrome']) {
    assert.ok(adaptive.includes(`<${layer} android:drawable="@drawable/yourtube_launcher_camera"`));
  }
  const camera = read('res/drawable/yourtube_launcher_camera.xml');
  assert.match(camera, /android:strokeColor="#C0D7AE"/);
  assert.equal([...camera.matchAll(/<path\b/g)].length, 2, 'outline body and lens');
});
