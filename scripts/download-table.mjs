import { repository } from './release-tools.mjs';

const start='<!-- current-downloads:start -->', end='<!-- current-downloads:end -->';
const legacyAndroid=/^\r?\n\r?\n## Android download\r?\n\r?\n(0\.1\.[1-9]\d{0,4}): \[APK\]\((https:\/\/github\.com\/everyonesoftware\/yourtube\/releases\/download\/v\1-android\/YourTube-\1\.apk)\) · \[SHA-256\]\(\2\.sha256\)(?=\r?\n\r?\n|\r?\n?$)/;

export function renderTable(windows, android) {
 const rows=['| Platform | Version | Download | Status |','| --- | --- | --- | --- |'];
 if(android) rows.push(`| Android | ${android.version} | [APK](${android.apkUrl}) · [SHA-256](${android.checksumUrl}) | Live account acceptance pending |`);
 if(windows) {
  const base=`https://github.com/${repository}/releases/download/${windows.tag}`;
  const installer=windows.installer?.name ?? 'YourTubeWindows-win-x64-Setup.exe';
  rows.push(`| Windows x64 | ${windows.version} | [Installer](${base}/${installer}) · [SHA-256](${base}/${installer}.sha256) | Proof of concept; authenticated account acceptance pending |`);
 }
 return rows.join('\n');
}

export function replaceTable(text, table) {
 if(text.split(start).length!==2 || text.split(end).length!==2 || text.indexOf(end)<text.indexOf(start)) throw new Error('Missing/ambiguous current-downloads markers');
 const suffix=text.slice(text.indexOf(end)+end.length);
 // The old publishers appended this exact generated block immediately after the table.
 // Leave any other heading, link, or user-written prose untouched.
 const remaining=table.includes('\n| Android |') ? suffix.replace(legacyAndroid,'') : suffix;
 return text.slice(0,text.indexOf(start)+start.length)+'\n'+table+'\n'+end+remaining;
}

export function withDownloadTable(text, windows, android) {
 const table=renderTable(windows,android);
 if(text.includes(start) || text.includes(end)) return replaceTable(text,table);
 return [text,`${start}\n${table}\n${end}`].filter(Boolean).join('\n\n');
}
