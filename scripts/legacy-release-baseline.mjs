import { basename } from 'node:path';
import { discoverAndroidDownload, discoverWindows } from './publication.mjs';

const platform = process.argv[2];
let record = null;
if (platform === 'android') {
  const published = discoverAndroidDownload({verifySource:true});
  if (published) record = {version:published.version,sourceSha:published.sourceSha,tag:`v${published.version}-android`,
    download:basename(published.apkUrl),checksum:basename(published.checksumUrl)};
} else if (platform === 'windows') {
  const manifest = discoverWindows()?.manifest;
  if (manifest) {
    const download = manifest.installer?.name ?? 'YourTubeWindows-win-x64-Setup.exe';
    record = {version:manifest.version,sourceSha:manifest.sourceSha,tag:manifest.tag,download,checksum:`${download}.sha256`};
  }
} else throw new Error('Unknown legacy release platform');
console.log(JSON.stringify(record));
