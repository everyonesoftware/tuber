import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import test from 'node:test';

test('standalone Android TV provisions heap for a cold D8 dependency merge', () => {
  const properties = readFileSync(new URL('../apps/android-tv/gradle.properties', import.meta.url), 'utf8');
  const daemonArgs = properties.split(/\r?\n/)
    .filter(line => /^\s*org\.gradle\.jvmargs\s*[:=]/.test(line));
  assert.equal(daemonArgs.length, 1, 'TV must set its own Gradle daemon arguments; the phone properties are not inherited');

  const heaps = [...daemonArgs[0].matchAll(/(?:[\s:=])-Xmx(\d+)([mMgG])(?=\s|$)/g)];
  assert.equal(heaps.length, 1, 'TV must set one explicit daemon heap limit');
  const [, size, unit] = heaps[0];
  const heapMiB = Number(size) * (unit.toLowerCase() === 'g' ? 1024 : 1);
  assert.ok(heapMiB >= 1536, `Keep the 1536 MiB TV daemon budget for cold D8 merges; found ${heapMiB} MiB`);
});

test('TV mirrors Maven Central for Actions plugin and dependency resolution only', () => {
  const settings = readFileSync(new URL('../apps/android-tv/settings.gradle.kts', import.meta.url), 'utf8');
  const ciCentral = /if\s*\(System\.getenv\("GITHUB_ACTIONS"\)\s*==\s*"true"\)\s*\{\s*maven\s*\{\s*url\s*=\s*uri\("https:\/\/maven-central\.storage-download\.googleapis\.com\/maven2\/"\)\s*\}\s*\}\s*else\s*\{\s*mavenCentral\(\)\s*\}/;
  const [plugins, dependencies] = settings.split('dependencyResolutionManagement');
  assert.match(plugins, ciCentral, 'TV plugin resolution must use the Actions mirror and keep ordinary Maven Central locally');
  assert.match(dependencies, ciCentral, 'TV dependency resolution must use the Actions mirror and keep ordinary Maven Central locally');
  for (const section of [plugins, dependencies]) {
    assert.equal([...section.matchAll(/\bmavenCentral\(\)/g)].length, 1, 'Maven Central must not also be queried on Actions');
  }

  const androidCommon = dependencies.match(/exclusiveContent\s*\{\s*forRepository\s*\{\s*maven\s*\{\s*url\s*=\s*endpoint\s*\}\s*\}\s*filter\s*\{([^{}]*)\}\s*\}/);
  assert.ok(androidCommon, 'Android Common must remain in a separate exclusive repository');
  assert.deepEqual(androidCommon[1].trim().split(/\r?\n/).map(line => line.trim()).sort(), [
    'includeModule("net.everyonesoftware.android", "apk-transfer")',
    'includeModule("net.everyonesoftware.android", "updates-ui")',
  ]);
});
