import test from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
const yaml=readFileSync(new URL('../.github/workflows/ci.yml',import.meta.url),'utf8');
test('YourTube has one pinned common release caller on trusted main',()=>{
 assert.equal((yaml.match(/^ {2}\w+:\s*$/gm)??[]).filter(line=>!line.includes('push:')&&!line.includes('workflow_dispatch:')).length,1);
 assert.match(yaml,/if: github.repository == 'everyonesoftware\/yourtube' && github.ref == 'refs\/heads\/main'/);
 assert.match(yaml,/uses: everyonesoftware\/workflows-common\/\.github\/workflows\/release-v1\.yml@[0-9a-f]{40}/);
 assert.match(yaml,/config: \.github\/release\.json/);
 assert.doesNotMatch(yaml,/runs-on:|steps:|gh release|publish-release|current-downloads/);
 for (const name of ['KEYSTORE_BASE64','KEYSTORE_PASSWORD','KEY_ALIAS','KEY_PASSWORD']) {
   assert.match(yaml,new RegExp(`secrets.ANDROID_${name}`));
 }
});

test('the README links to Latest and release maintenance never rewrites it',()=>{
 const readme=readFileSync(new URL('../README.md',import.meta.url),'utf8');
 const refresh=readFileSync(new URL('../scripts/current-downloads.mjs',import.meta.url),'utf8');
 const downloads=readme.match(/^## Current downloads\r?\n\r?\n([\s\S]*?)(?=^## )/m)?.[1]?.trim();
 assert.equal(downloads,'[Latest release](https://github.com/everyonesoftware/yourtube/releases/latest)');
 assert.doesNotMatch(refresh,/contents\/README\.md/);
});


test('live playback probe is manual, retains failure evidence, and has no release authority',()=>{
 const probe=readFileSync(new URL('../.github/workflows/live-playback.yml',import.meta.url),'utf8');
 assert.match(probe,/^on:\r?\n  workflow_dispatch:\r?\npermissions:/m);
 assert.match(probe,/permissions:\s+contents: read/);
 assert.match(probe,/runs-on: windows-2022/);
 assert.match(probe,/run: .*scripts\/test-windows-playback\.ps1 .*github\.sha/);
 assert.match(probe,/if: always\(\)[\s\S]*name: windows-live-playback-evidence/);
 assert.doesNotMatch(probe,/continue-on-error|publish-release|windows-release|contents: write/);
});

test('controlled Windows smoke runs independently of live YouTube and releases',()=>{
 const smoke=readFileSync(new URL('../.github/workflows/windows-fixtures.yml',import.meta.url),'utf8');
 assert.match(smoke,/^on:\r?\n  workflow_dispatch:\r?\npermissions:/m);
 assert.match(smoke,/permissions:\s+contents: read/);
 assert.match(smoke,/test-windows-playback\.ps1 -Fixture -SourceSha .*github\.sha/);
 assert.match(smoke,/test-windows-settings\.ps1 -SourceSha .*github\.sha/);
 for (const name of ['native-playback-fixture', 'native-settings'])
   assert.match(smoke,new RegExp(`if: always\\(\\)[\\s\\S]*name: ${name}\\r?\\n\\s+path: artifacts/${name}/evidence`));
 assert.doesNotMatch(smoke,/continue-on-error|publish-release|windows-release|contents: write/);
 assert.doesNotMatch(yaml,/windows-fixtures|test-windows-settings\.ps1/);
});
