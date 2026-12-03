import test from 'node:test';
import assert from 'node:assert/strict';
import { renderTable, replaceTable } from '../scripts/download-table.mjs';
import { selectsWindows } from '../scripts/release-tools.mjs';

test('table uses actual independent published version and preserves surrounding prose',()=>{
 const table=renderTable({version:'0.1.2',tag:'v0.1.2'});
 assert.match(table,/releases\/download\/v0\.1\.2\/YourTubeWindows-win-x64-Setup.exe/);
 assert.match(table,/Setup.exe.sha256/);
 assert.match(table,/Proof of concept/);
 const old='before\n<!-- current-downloads:start -->\nold\n<!-- current-downloads:end -->\nafter';
 const replaced=replaceTable(old,table);
 assert.equal(replaced,`before\n<!-- current-downloads:start -->\n${table}\n<!-- current-downloads:end -->\nafter`);
 assert.equal(replaceTable(replaced,table),replaced);
 assert.throws(()=>replaceTable('no markers',table));
 assert.equal(selectsWindows(['scripts/download-table.mjs']),false);
});

test('the unified table migrates the generated Android section without removing unrelated notes',()=>{
 const base='https://github.com/everyonesoftware/yourtube/releases/download/v0.1.126-android';
 const apkUrl=`${base}/YourTube-0.1.126.apk`;
 const table=renderTable({version:'0.1.115',tag:'v0.1.115'}, {version:'0.1.126',apkUrl,checksumUrl:`${apkUrl}.sha256`});
 assert.deepEqual(table.split('\n').slice(2).map(row=>row.split('|').slice(1,3).map(value=>value.trim())),
  [['Android','0.1.126'],['Windows x64','0.1.115']]);
 const legacy=`## Android download\n\n0.1.126: [APK](${apkUrl}) · [SHA-256](${apkUrl}.sha256)`;
 const prose='## Notes\n\n## Android download\n\nA hand-written note stays.';
 const markers='<!-- current-downloads:start -->\nold\n<!-- current-downloads:end -->';
 const before=`## Fixes\n\n${markers}\n\n${legacy}\n\n${prose}`;
 const after=`## Fixes\n\n${markers.replace('\nold\n',`\n${table}\n`)}\n\n${prose}`;
 assert.equal(replaceTable(before,table),after);
 assert.equal(replaceTable(after,table),after);
});
