import { readFileSync } from 'node:fs';
import assert from 'node:assert/strict';
import test from 'node:test';

const source = new URL('../apps/android/app/src/main/', import.meta.url);
const read = path => readFileSync(new URL(path, source), 'utf8');

test('Android application and round launcher use the Tuber Root Cellar artwork', () => {
  const app = read('AndroidManifest.xml').match(/<application\b[^>]*>/)?.[0];
  const icon = /android:icon="@mipmap\/(\w+)"/.exec(app)?.[1];
  assert.ok(icon);
  assert.ok(app.includes(`android:roundIcon="@mipmap/${icon}"`));
  assert.match(read('res/values/strings.xml'), /<string name="app_name">Tuber<\/string>/);
  const adaptive = read(`res/mipmap-anydpi-v26/${icon}.xml`);
  assert.match(adaptive, /<adaptive-icon\b/);
  assert.match(adaptive, /<background android:drawable="@color\/tuber_launcher_background"/);
  for (const layer of ['foreground', 'monochrome']) {
    assert.ok(adaptive.includes(`<${layer} android:drawable="@drawable/tuber_launcher_${layer}"`));
    const png = readFileSync(new URL(`res/drawable-nodpi/tuber_launcher_${layer}.png`, source));
    assert.equal(png.subarray(0,8).toString('hex'), '89504e470d0a1a0a');
    assert.equal(png.readUInt32BE(16), png.readUInt32BE(20), 'square adaptive layer');
  }
});
